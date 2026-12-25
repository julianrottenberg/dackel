package nod.client

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import nod.client.logic.PendingChat
import nod.client.logic.PendingShare
import nod.client.logic.PendingShortcut
import nod.client.logic.PendingTask
import nod.client.notify.HeldBackAlerts
import nod.client.notify.LockedHint
import nod.client.notify.NotificationScheduler
import nod.client.ui.NodApp
import nod.client.ui.NodController
import nod.client.ui.SecureActivity

class MainActivity : SecureActivity() {
    private val controller by viewModels<NodController>()

    override fun onCreate(savedInstanceState: Bundle?) {
        forgetIntent()
        super.onCreate(savedInstanceState)
        takeRoutedChat()
        NotificationScheduler(this).applySaved()
        enableEdgeToEdge()
        setContent {
            NodApp(
                controller = controller,
                onOpenLogin = ::openLogin,
                onNotificationsRequested = ::requestNotifications,
            )
        }
    }

    /** A router may have left something while this activity was already in front. */
    override fun onResume() {
        super.onResume()
        LockedHint.clearWhenUnlocked(this)
        // Also after Android's own question and after its settings page.
        HeldBackAlerts.showIfAllowed(this)
        takeRoutedChat()
    }

    override fun onNewIntent(intent: Intent) {
        takeRoutedChat()
        super.onNewIntent(launch())
        forgetIntent()
    }

    /** Only a tap, a shortcut or a share that came through the app's own code leaves something to open (APP-1). */
    private fun takeRoutedChat() {
        // Of these three the last tap counts. A share stays beside them and opens on top, so it is never lost.
        PendingChat.take()?.let {
            controller.requestedChat = it
            controller.requestedShortcut = null
            controller.requestedTask = null
        }
        PendingTask.take()?.let {
            controller.requestedTask = it
            controller.requestedChat = null
            controller.requestedShortcut = null
        }
        PendingShortcut.take()?.let {
            controller.requestedShortcut = it
            controller.requestedChat = null
            controller.requestedTask = null
        }
        PendingShare.takeFresh()?.let { controller.requestedShare = it }
    }

    /** Any app can start this one. What it sends along is never read (APP-1). */
    private fun forgetIntent() {
        intent = launch()
    }

    /** What the home screen sends. */
    private fun launch() = Intent.makeMainActivity(componentName)

    /** Only Tailscale's own sign-in page may be opened from the login button (NET-7). */
    private fun openLogin(url: String) {
        val uri = runCatching { url.toUri() }.getOrNull() ?: return
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host != "login.tailscale.com") return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }

    private fun requestNotifications() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
    }
}
