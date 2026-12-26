package nod.client.notify

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import nod.client.logic.ClipboardText
import java.security.MessageDigest

/**
 * One app that may read notifications. [key] is what the owner's yes is kept under: the package and who signed it,
 * so another app that takes the same package name later is asked about again.
 */
data class Reader(val packageName: String, val key: String, val name: String)

/** Apps that may read every notification on the phone, other than those that came with it (ACT-5). */
object OtherListeners {
    val setting: Uri = Settings.Secure.getUriFor("enabled_notification_listeners")

    /** Null when Android does not say. */
    fun readers(context: Context): List<Reader>? = runCatching {
        NotificationManagerCompat.getEnabledListenerPackages(context).filterNot { isSystem(context, it) }.sorted()
            .map { Reader(it, "$it ${signer(context, it)}", name(context, it)) }
    }.getOrNull()

    /** Whether one reads along that the owner did not allow Nod's words. When Android does not say, the answer is yes. */
    fun present(context: Context, trusted: Set<String> = emptySet()): Boolean =
        readers(context)?.any { it.key !in trusted } ?: true

    /** Whether Android keeps the text off the lock screen. Null when it does not tell. */
    fun lockScreenHides(context: Context): Boolean? = runCatching {
        Settings.Secure.getInt(context.contentResolver, "lock_screen_allow_private_notifications", 0) == 0
    }.getOrNull()

    private const val MAX_LABEL = 40

    /** An app chooses its own label, so the package stands next to it, and the label is marked and cut like any foreign text. */
    private fun name(context: Context, packageName: String): String {
        val label = runCatching {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString().trim() }
        }.getOrNull()
        return if (label.isNullOrEmpty() || label == packageName) packageName else "${ClipboardText.mark(label).take(MAX_LABEL)} ($packageName)"
    }

    /** The SHA-256 of the certificates the app is signed with now, or nothing when Android hides the app. */
    private fun signer(context: Context, packageName: String): String = runCatching {
        val signers = context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners.orEmpty()
        signers.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString() }.sorted().joinToString("+")
    }.getOrDefault("")

    /** An app Android does not let us see counts as another one. */
    private fun isSystem(context: Context, name: String): Boolean = try {
        context.packageManager.getApplicationInfo(name, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
