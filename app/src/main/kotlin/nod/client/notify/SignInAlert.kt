package nod.client.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.time.Instant
import nod.client.MainActivity
import nod.client.R

/**
 * Without a Tailscale sign-in no question and no approval reaches the phone, and nothing else would say so.
 * One notification with sound when it ran out, and one in the last days before.
 */
object SignInAlert {
    const val ID = 2003
    private const val SOON_MILLIS = 3 * 24 * 60 * 60_000L
    private const val NEEDED = "needed"

    fun needed(context: Context) = once(context, NEEDED, context.getString(R.string.notif_sign_in_title), context.getString(R.string.notif_sign_in_text))

    /** The node runs. [expiry] is RFC 3339, or empty when the sign-in does not run out. */
    fun running(context: Context, expiry: String, nowMillis: Long = System.currentTimeMillis()) {
        val ends = runCatching { Instant.parse(expiry).toEpochMilli() }.getOrNull()
        if (ends == null || ends - nowMillis !in 0..SOON_MILLIS) {
            clear(context)
            return
        }
        once(
            context,
            "soon $expiry",
            context.getString(R.string.notif_sign_in_soon_title, LoopStatusText.clock(context, ends)),
            context.getString(R.string.notif_sign_in_soon_text),
        )
    }

    fun clear(context: Context) {
        if (NotificationState.signInAlert(context).isEmpty()) return
        NotificationState.setSignInAlert(context, "")
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }

    private fun once(context: Context, state: String, title: String, text: String) {
        if (NotificationState.signInAlert(context) == state) return
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationChannels.ensure(context)
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = Notification.Builder(context, NotificationChannels.APPROVALS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, 3, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
        val shown = runCatching { context.getSystemService(NotificationManager::class.java).notify(ID, notification) }.isSuccess
        if (shown) NotificationState.setSignInAlert(context, state)
    }
}
