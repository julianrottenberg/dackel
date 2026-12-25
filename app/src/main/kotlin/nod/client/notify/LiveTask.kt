package nod.client.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import androidx.core.content.edit
import androidx.core.net.toUri
import nod.client.R
import nod.client.data.NotificationContent
import nod.client.data.SettingsStore
import nod.client.logic.ClipboardText
import nod.client.logic.NotificationRouting
import nod.client.model.NodTask

/**
 * One task the owner follows in a silent notification: the step it is at, and a way to stop it.
 * The checks that already run for the alerts keep it fresh. It asks Nod for nothing itself.
 */
object LiveTask {
    const val ID = 2005
    private const val PREFS = "nod_live_task"
    private const val KEY_TASK = "task"
    private const val MAX_WORDS = 100
    private val lock = Any()

    fun followed(context: Context): String? = prefs(context).getString(KEY_TASK, null)

    /** False when Android does not let the app show it. */
    fun follow(context: Context, task: NodTask, content: NotificationContent? = null): Boolean = synchronized(lock) {
        if (!allowed(context)) return false
        prefs(context).edit { putString(KEY_TASK, task.id) }
        show(context, task, content)
        true
    }

    fun unfollow(context: Context) = synchronized(lock) {
        prefs(context).edit { remove(KEY_TASK) }
        manager(context)?.cancel(ID)
    }

    /** Called with every fresh state. A task that ended says so once and is followed no longer. */
    fun update(context: Context, tasks: List<NodTask>, content: NotificationContent? = null) = synchronized(lock) {
        val id = followed(context) ?: return@synchronized
        val task = tasks.firstOrNull { it.id == id }
        // The owner swiped it away, or took the permission back.
        val gone = !allowed(context) || manager(context)?.activeNotifications.orEmpty().none { it.id == ID }
        if (task == null || gone) {
            prefs(context).edit(commit = true) { remove(KEY_TASK) }
            manager(context)?.cancel(ID)
            return@synchronized
        }
        if (!task.isOpen) prefs(context).edit(commit = true) { remove(KEY_TASK) }
        show(context, task, content)
    }

    private fun show(context: Context, task: NodTask, content: NotificationContent?) {
        NotificationChannels.ensure(context)
        val chosen = content ?: runCatching { SettingsStore(context).load() }.getOrNull()?.notificationContent ?: NotificationContent.HIDDEN
        runCatching { manager(context)?.notify(ID, notification(context, task, NotificationPoster.allowedContent(context, chosen))) }
    }

    internal fun notification(context: Context, task: NodTask, content: NotificationContent): Notification {
        val kind = context.getString(
            when {
                task.status == "done" -> R.string.live_done
                !task.isOpen -> R.string.live_stopped
                task.needsYou -> R.string.live_needs_you
                else -> R.string.live_working
            },
        )
        val count = task.steps.size
        val at = (task.stepIndex + 1).coerceIn(1, count.coerceAtLeast(1))
        val steps = if (count > 1 && task.isOpen) context.getString(R.string.live_step, at, count) else ""
        fun base() = Notification.Builder(context, NotificationChannels.LIVE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(kind)
            .setContentIntent(tap(context, task.id, stop = false))
            .setOngoing(task.isOpen)
            .setAutoCancel(!task.isOpen)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
        val builder = base()
        when (content) {
            NotificationContent.HIDDEN -> return builder.setVisibility(Notification.VISIBILITY_SECRET).withStop(context, task).build()
            NotificationContent.TYPE_ONLY -> builder.setContentText(steps)
            NotificationContent.FULL_TEXT -> {
                val now = task.now.ifBlank { task.steps.getOrNull(task.stepIndex).orEmpty() }
                builder.setContentTitle(words(task.title).ifBlank { kind })
                builder.setContentText(if (task.isOpen && !task.needsYou) words(now).ifBlank { kind } else kind)
                if (steps.isNotEmpty()) builder.setSubText(steps)
            }
        }
        if (count > 1 && task.isOpen) builder.setProgress(count, at - 1, false)
        return builder
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(base().setVisibility(Notification.VISIBILITY_SECRET).build())
            .withStop(context, task)
            .build()
    }

    /** It only opens the task's page, which asks once more. Android asks for the unlock first (ACT-6). */
    private fun Notification.Builder.withStop(context: Context, task: NodTask): Notification.Builder {
        if (!task.isOpen) return this
        return addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_stop),
                context.getString(R.string.live_stop),
                tap(context, task.id, stop = true),
            ).setAuthenticationRequired(true).setContextual(false).build(),
        )
    }

    private fun tap(context: Context, taskId: String, stop: Boolean): PendingIntent {
        val intent = Intent(context, NotificationRouterActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setData((if (stop) "nod-task:stop" else "nod-task:open").toUri())
            .putExtra(NotificationRouting.EXTRA_TASK_ID, taskId)
            .putExtra(NotificationRouting.EXTRA_STOP, stop)
        return PendingIntent.getActivity(context, ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun words(text: String): String = ClipboardText.mark(text).take(MAX_WORDS)

    private fun allowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun manager(context: Context): NotificationManager? = context.getSystemService(NotificationManager::class.java)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
