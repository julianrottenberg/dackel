package nod.client

import android.app.Activity
import android.os.Looper
import android.view.View
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import nod.client.ui.NodController
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/**
 * Waits until the app has read its settings. That runs off the main thread and comes back to it,
 * which Robolectric runs only when asked. Without the asking, a slow computer waits here forever.
 */
fun AndroidComposeTestRule<*, *>.waitForSettings(controller: NodController) = waitUntil(10_000) {
    shadowOf(Looper.getMainLooper()).idle()
    controller.settings != null
}

/**
 * Waits for something the app does on its own. Robolectric empties the main thread's queue between two tests, and with it
 * the message that tells Compose of a change. On a phone nothing empties it. `waitForIdle` tells Compose here.
 */
fun ComposeTestRule.waitFor(what: () -> Boolean) = waitUntil(10_000) {
    shadowOf(Looper.getMainLooper()).idle()
    waitForIdle()
    what()
}

/** Robolectric leaves a finished activity standing, so this asks whether it finished itself. */
fun ComposeTestRule.waitUntilFinished(scenario: ActivityScenario<out Activity>) = waitFor {
    scenario.state == Lifecycle.State.DESTROYED || run {
        var finishing = false
        scenario.onActivity { finishing = it.isFinishing }
        finishing
    }
}

/** A dialog's buttons count once its window has had the focus for a moment. Robolectric never gives it the focus. */
fun AndroidComposeTestRule<*, *>.passDialogGuard() {
    runOnUiThread {
        val root = View::class.java.getMethod("getViewRootImpl").invoke(ShadowDialog.getLatestDialog().window!!.decorView)
        root!!.javaClass.getMethod("windowFocusChanged", Boolean::class.javaPrimitiveType).invoke(root, true)
        shadowOf(Looper.getMainLooper()).idle()
    }
    waitForIdle()
    mainClock.advanceTimeBy(1_000)
    waitForIdle()
}
