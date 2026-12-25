package nod.client.notify

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import nod.client.MainActivity
import nod.client.R

/**
 * Notifications whose content is hidden do not appear on the lock screen at all. One line without content
 * stands in for them there, so the owner sees that something came (ACT-5). It goes once the phone is unlocked.
 */
object LockedHint {
    const val ID = 2004

    fun show(context: Context) {
        if (!locked(context)) return
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationChannels.ensure(context)
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = Notification.Builder(context, NotificationChannels.LOCKED)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(context.getString(R.string.notif_locked_title))
            .setContentIntent(PendingIntent.getActivity(context, 4, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ID, notification) }
        // The phone may have been unlocked while this was on its way.
        clearWhenUnlocked(context)
    }

    fun clearWhenUnlocked(context: Context) {
        if (!locked(context)) clear(context)
    }

    fun clear(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    private fun locked(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
}
