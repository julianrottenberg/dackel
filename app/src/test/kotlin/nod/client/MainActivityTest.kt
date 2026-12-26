package nod.client

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import nod.client.logic.NotificationRouting
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    // Android grants it at the install, Robolectric does not.
    @get:Rule(order = 0)
    val permission = object : ExternalResource() {
        override fun before() =
            shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun showsItsNameAndVersion() {
        shown("Unofficial client")
        compose.onNodeWithText("Watchtide").assertIsDisplayed()
        compose.onNodeWithText("Unofficial client").assertIsDisplayed()
        compose.onNodeWithText("Version ${BuildConfig.VERSION_NAME}").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de")
    fun speaksGerman() {
        shown("Inoffizielle App")
        compose.onNodeWithText("Inoffizielle App").assertIsDisplayed()
    }

    /** The first screen draws once the settings are read from disk. */
    private fun shown(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Nothing of an intent that another app sends is left for the app to read (APP-1). */
    @Test
    fun forgetsIntents() {
        val foreign = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/")).putExtra("key", "value")
        val controller = Robolectric.buildActivity(MainActivity::class.java, Intent(foreign)).setup()
        val launch = Intent.makeMainActivity(controller.get().componentName).toUri(0)
        assertEquals(launch, controller.get().intent.toUri(0))
        controller.newIntent(Intent(foreign))
        assertEquals(launch, controller.get().intent.toUri(0))
    }

    /** A chat id extra from any intent never opens a chat (APP-1). */
    @Test
    fun ignoresChatIdExtra() {
        shown("Unofficial client")
        val onNewIntent = MainActivity::class.java
            .getDeclaredMethod("onNewIntent", Intent::class.java)
            .apply { isAccessible = true }
        compose.runOnUiThread {
            onNewIntent.invoke(
                compose.activity,
                Intent(compose.activity, MainActivity::class.java)
                    .putExtra(NotificationRouting.EXTRA_CHAT_ID, "bot-ben"),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Unofficial client").assertIsDisplayed()
    }

    /** Android keeps other apps' windows off this one (APP-4). */
    @Test
    fun hidesOverlays() {
        val attributes = compose.activity.window.attributes
        val flags = WindowManager.LayoutParams::class.java.getField("privateFlags").getInt(attributes)
        val hideOverlays = WindowManager.LayoutParams::class.java.getField("SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS").getInt(null)
        assertEquals(hideOverlays, flags and hideOverlays)
    }

    /** Android keeps no picture of the window for Recents (DAT-4). Robolectric does not record the call, so this does. */
    @Test
    fun staysOutOfRecents() {
        val client = Class.forName("android.app.ActivityClient")
        val type = Class.forName("android.app.IActivityClientController")
        val set = client.getMethod("setActivityClientController", type)
        val get = client.getDeclaredMethod("getActivityClientController").apply { isAccessible = true }
        val system = get.invoke(null)
        val pictures = mutableListOf<Any?>()
        val recorder = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, arguments ->
            if (method.name == "setRecentsScreenshotEnabled") pictures += arguments[1]
            method.invoke(system, *arguments.orEmpty())
        }
        set.invoke(null, recorder)
        try {
            Robolectric.buildActivity(MainActivity::class.java).setup()
        } finally {
            set.invoke(null, system)
        }
        assertEquals(listOf<Any?>(false), pictures)
    }

    /** A touch that came through another app's window never reaches a control (APP-4). */
    @Test
    fun dropsObscuredTouches() {
        var touches = 0
        compose.runOnUiThread {
            val view = View(compose.activity)
            view.setOnTouchListener { _, _ -> touches++; true }
            compose.activity.setContentView(view)
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            compose.activity.dispatchTouchEvent(touch(MotionEvent.FLAG_WINDOW_IS_OBSCURED))
            assertEquals(0, touches)
            compose.activity.dispatchTouchEvent(touch(0))
            assertEquals(1, touches)
        }
    }

    private fun touch(flags: Int): MotionEvent = MotionEvent.obtain(
        0, 0, MotionEvent.ACTION_DOWN, 1, arrayOf(PointerProperties().apply { id = 0 }), arrayOf(PointerCoords().apply { x = 100f; y = 100f }),
        0, 0, 1f, 1f, 0, 0, 0, flags,
    )
}
