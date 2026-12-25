package nod.client.notify

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** Apps that may read every notification on the phone, other than those that came with it (ACT-5). */
object OtherListeners {
    val setting: Uri = Settings.Secure.getUriFor("enabled_notification_listeners")

    /** When Android does not say, the answer is yes. */
    fun present(context: Context): Boolean = runCatching {
        NotificationManagerCompat.getEnabledListenerPackages(context).any { !isSystem(context, it) }
    }.getOrDefault(true)

    /** An app Android does not let us see counts as another one. */
    private fun isSystem(context: Context, name: String): Boolean = try {
        context.packageManager.getApplicationInfo(name, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
