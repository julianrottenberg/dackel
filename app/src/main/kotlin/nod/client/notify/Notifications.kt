package nod.client.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.asContextElement
import nod.client.MainActivity
import nod.client.R
import nod.client.data.AppSettings
import nod.client.data.NotificationContent
import nod.client.data.NotificationMode
import nod.client.data.SettingsStore
import nod.client.logic.ClipboardText
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.NotificationLogic
import nod.client.logic.NotificationPolicy
import nod.client.logic.NotificationRouting
import nod.client.logic.PendingNotification
import nod.client.logic.PostedItem
import nod.client.logic.QuickAction
import nod.client.logic.QuickReplyLogic
import nod.client.logic.QuietHours
import nod.client.logic.SeenCodec
import nod.client.logic.SeenState
import nod.client.logic.VisibleChat
import nod.client.net.NetCall
import nod.client.net.NodApiClient
import nod.client.net.TlsProxyTransport
import nod.client.net.Tunnels
import nod.client.net.preferences
import nod.client.ts.NetworkWatch
import nod.client.ts.TailscaleManager
import nod.client.ts.TailscaleStart
import nod.client.widget.NodWidget

/** Bookkeeping only: message ids and approval ids, never message text or tokens. */
class AlertStore(private val context: Context) {
    private val file: File get() = File(context.noBackupFilesDir, "bg/seen.json")

    fun load(): SeenState {
        val target = file
        if (!target.isFile) return SeenState()
        return try {
            SeenCodec.decode(target.readText(Charsets.UTF_8)) ?: SeenState()
        } catch (_: Exception) {
            SeenState()
        }
    }

    fun save(state: SeenState) {
        val dir = file.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val temp = File(dir, "seen.json.tmp")
        temp.writeText(SeenCodec.encode(state), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(SeenCodec.encode(state), Charsets.UTF_8)
            temp.delete()
        }
    }

    /** What the checks kept about one server. The next server starts from nothing. */
    fun clear() {
        cleared.incrementAndGet()
        file.delete()
        QuietPrefsStore(context).forget()
        NotificationState.recordLastChecked(context, 0L)
    }

    companion object {
        /** Counts [clear], so that a check which was still asking the old server keeps nothing of it. */
        internal val cleared = AtomicInteger()
    }
}

/** Whether instant alerts are paused after a timeout or a boot, never settings values. */
object NotificationState {
    private const val PREFS = "nod_notifications"
    private const val KEY_INSTANT_PAUSED = "instant_paused"
    private const val KEY_TAG_SALT = "tag_salt"
    private const val KEY_LOOP_STATE = "loop_state"
    private const val KEY_LOOP_SINCE = "loop_unreachable_since"
    private const val KEY_LAST_CHECKED = "last_checked_at"
    private const val KEY_SIGN_IN_ALERT = "sign_in_alert"
    private const val KEY_HELD_BACK = "held_back"
    private val saltLock = Any()

    /** An approval or question arrived while Android allowed no notifications, and was not shown yet. */
    fun isHeldBack(context: Context): Boolean = prefs(context).getBoolean(KEY_HELD_BACK, false)

    fun setHeldBack(context: Context, held: Boolean) {
        if (held != isHeldBack(context)) prefs(context).edit { putBoolean(KEY_HELD_BACK, held) }
    }

    /** Which sign-in alert was posted last, or empty. */
    fun signInAlert(context: Context): String = prefs(context).getString(KEY_SIGN_IN_ALERT, "").orEmpty()

    fun setSignInAlert(context: Context, state: String) = prefs(context).edit { putString(KEY_SIGN_IN_ALERT, state) }

    /** A random value of this install, so the tags on notifications mean nothing outside the app. */
    fun tagSalt(context: Context): ByteArray {
        synchronized(saltLock) {
            val prefs = prefs(context)
            val kept = runCatching { prefs.getString(KEY_TAG_SALT, null) }.getOrNull()
                ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            if (kept != null && kept.size == SALT_BYTES) return kept
            val fresh = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
            prefs.edit(commit = true) { putString(KEY_TAG_SALT, Base64.getEncoder().encodeToString(fresh)) }
            return fresh
        }
    }

    private const val SALT_BYTES = 32

    fun isInstantPaused(context: Context): Boolean =
        prefs(context).getBoolean(KEY_INSTANT_PAUSED, false)

    fun setInstantPaused(context: Context, paused: Boolean) {
        prefs(context).edit { putBoolean(KEY_INSTANT_PAUSED, paused) }
    }

    /** The last status the running loop reported, so settings show the same truth as the notification. */
    fun loopStatus(context: Context): LoopStatus {
        val prefs = prefs(context)
        return when (prefs.getString(KEY_LOOP_STATE, null)) {
            "connected" -> LoopStatus.Connected
            "unreachable" -> LoopStatus.NotReachable(prefs.getLong(KEY_LOOP_SINCE, 0L))
            "login" -> LoopStatus.NeedsTailscaleLogin
            else -> LoopStatus.Connecting
        }
    }

    fun saveLoopStatus(context: Context, status: LoopStatus) {
        prefs(context).edit {
            when (status) {
                LoopStatus.Connecting -> putString(KEY_LOOP_STATE, "connecting")
                LoopStatus.Connected -> putString(KEY_LOOP_STATE, "connected")
                is LoopStatus.NotReachable -> {
                    putString(KEY_LOOP_STATE, "unreachable")
                    putLong(KEY_LOOP_SINCE, status.sinceMillis)
                }
                LoopStatus.NeedsTailscaleLogin -> putString(KEY_LOOP_STATE, "login")
            }
        }
    }

    fun lastCheckedAt(context: Context): Long = prefs(context).getLong(KEY_LAST_CHECKED, 0L)

    fun recordLastChecked(context: Context, atMillis: Long) {
        prefs(context).edit { putLong(KEY_LAST_CHECKED, atMillis) }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

data class NotificationPostResult(val posted: Int, val permissionMissing: Boolean = false)

object NotificationChannels {
    const val SERVICE = "nod_service"
    const val MESSAGES = "nod_messages"
    const val MESSAGES_QUIET = "nod_messages_quiet"
    const val APPROVALS = "nod_approvals"
    const val SUMMARIES = "nod_summaries"
    const val LOCKED = "nod_locked"
    const val LIVE = "nod_live"

    fun ensure(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                SERVICE,
                context.getString(R.string.channel_service),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                MESSAGES,
                context.getString(R.string.channel_messages),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        )
        // Android keeps a channel's importance after creation, so quiet hours need their own low channel.
        manager.createNotificationChannel(
            NotificationChannel(
                MESSAGES_QUIET,
                context.getString(R.string.channel_messages_quiet),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                APPROVALS,
                context.getString(R.string.channel_approvals),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                SUMMARIES,
                context.getString(R.string.channel_summaries),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                LOCKED,
                context.getString(R.string.channel_locked),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                LIVE,
                context.getString(R.string.channel_live),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { lockscreenVisibility = Notification.VISIBILITY_SECRET }
        )
    }
}

object NotificationPoster {
    const val PAUSED_ID = 2002

    /** Outside the child id ranges below, so a group summary never shares a child's number. */
    const val SUMMARY_ID = 2_950_000
    private const val REMEMBERED_PER_CHAT = 64
    private const val MAX_PREVIEW_CHARS = 100
    private const val HELPER_NAME_MAX_CHARS = 40

    fun serviceNotification(context: Context, status: LoopStatus = LoopStatus.Connecting): Notification {
        NotificationChannels.ensure(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pending = PendingIntent.getActivity(
            context,
            1,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(context, NotificationChannels.SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(context.getString(R.string.notif_service_title))
            .setContentText(LoopStatusText.text(context, status))
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
    }

    internal fun notificationId(kind: NotificationKind, itemId: String): Int {
        val needsYou = kind == NotificationKind.APPROVAL || kind == NotificationKind.QUESTION
        return (if (needsYou) 2_000_000 else 1_000_000) + (itemId.hashCode() and 0x7fffffff) % 900_000
    }

    /** Another app that reads notifications would read Nod's words too, so the owner has to allow that app first (ACT-5). */
    internal fun allowedContent(
        context: Context,
        chosen: NotificationContent,
        trusted: () -> Set<String> = { trustedReaders(context) },
    ): NotificationContent =
        if (chosen == NotificationContent.FULL_TEXT && strangerReads(context, trusted)) NotificationContent.TYPE_ONLY else chosen

    /** The settings are read only when there is another reader at all. */
    internal fun strangerReads(context: Context, trusted: () -> Set<String> = { trustedReaders(context) }): Boolean =
        OtherListeners.present(context) && OtherListeners.present(context, trusted())

    /** Takes the text out of what is shown when an app reads along that the owner did not allow. */
    fun hideFromStrangers(context: Context) {
        if (strangerReads(context)) takeTextAway(context)
    }

    private fun trustedReaders(context: Context): Set<String> =
        runCatching { SettingsStore(context).load() }.getOrNull()?.trustedReaders.orEmpty()

    fun postTest(context: Context): NotificationPostResult {
        val item = PendingNotification(
            kind = NotificationKind.MESSAGE,
            id = "test-notification",
            chatKey = NotificationLogic.MAIN_CHAT,
            previewText = context.getString(R.string.notify_test_preview),
        )
        // Without buttons: a reply to it would be a real message to Nod.
        return post(context, NotificationDecision(listOf(item), SeenState(initialized = true)), actionsOverride = false)
    }

    fun post(
        context: Context,
        decision: NotificationDecision,
        contentOverride: NotificationContent? = null,
        actionsOverride: Boolean? = null,
        quiet: Boolean = false,
    ): NotificationPostResult {
        if (decision.items.isEmpty()) return NotificationPostResult(0)
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return NotificationPostResult(0, permissionMissing = true)
        }
        NotificationChannels.ensure(context)
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return NotificationPostResult(0)
        val saved = if (contentOverride != null && actionsOverride != null) null else runCatching { SettingsStore(context).load() }.getOrNull()
        val chosen = contentOverride
            ?: saved?.notificationContent
            ?: NotificationContent.HIDDEN
        val content = allowedContent(context, chosen)
        val withActions = actionsOverride ?: saved?.notificationActions ?: true
        var posted = 0
        var refused = false
        val touched = LinkedHashMap<String, String>()
        for (item in decision.items) {
            val tag = tagFor(context, item.chatKey)
            touched[tag] = item.chatKey
            // The owner has this chat open and sees the message there.
            if (item.chatKey == VisibleChat.current()) continue
            val needsYou = item.kind == NotificationKind.APPROVAL || item.kind == NotificationKind.QUESTION
            val channel = when {
                needsYou -> NotificationChannels.APPROVALS
                quiet -> NotificationChannels.MESSAGES_QUIET
                else -> NotificationChannels.MESSAGES
            }
            val titleRes = when (item.kind) {
                NotificationKind.APPROVAL -> R.string.notif_approval_title
                NotificationKind.QUESTION -> R.string.notif_question_title
                NotificationKind.MESSAGE -> R.string.notif_message_title
            }
            val notificationId = notificationId(item.kind, item.id)
            val intent = Intent(context, NotificationRouterActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                data = QuickReplyLogic.tapUri(notificationId, item.chatKey, item.id).toUri()
                putExtra(NotificationRouting.EXTRA_CHAT_ID, item.chatKey)
            }
            val pending = PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val genericText = context.getString(R.string.notif_generic_text)
            val kindTitle = context.getString(titleRes)
            // ACT-5: helper names come from Nod's model and appear only in FULL_TEXT, marked and cut.
            val title = if (content == NotificationContent.FULL_TEXT &&
                item.helperName.isNotBlank() &&
                item.chatKey != NotificationLogic.MAIN_CHAT
            ) {
                context.getString(
                    if (needsYou) R.string.notif_helper_asks else R.string.notif_helper_title,
                    ClipboardText.mark(item.helperName).take(HELPER_NAME_MAX_CHARS),
                )
            } else {
                kindTitle
            }
            val builder = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(context.getColor(R.color.ic_launcher_background))
                .setContentTitle(title)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setGroup(tag)
                .setLocalOnly(true)
            when (content) {
                NotificationContent.HIDDEN -> builder.setContentText(genericText)
                // Kind only already says the kind in the title; repeating it as body adds nothing (L10).
                NotificationContent.TYPE_ONLY -> Unit
                NotificationContent.FULL_TEXT -> {
                    val preview = ClipboardText.mark(item.previewText.take(MAX_PREVIEW_CHARS), keepEmoji = true)
                    builder.setContentText(if (preview.isBlank()) kindTitle else preview)
                }
            }
            if (content == NotificationContent.HIDDEN) {
                builder.setVisibility(Notification.VISIBILITY_SECRET)
            } else {
                // On a lock screen that hides sensitive content only the public version shows. Android's own
                // setting decides that, as the owner's choice of the text says.
                builder.setVisibility(Notification.VISIBILITY_PRIVATE)
                val publicBuilder = Notification.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setColor(context.getColor(R.color.ic_launcher_background))
                    .setContentTitle(kindTitle)
                    .setContentText(genericText)
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .setGroup(tag)
                    .setLocalOnly(true)
                    .setVisibility(Notification.VISIBILITY_SECRET)
                builder.setPublicVersion(publicBuilder.build())
            }
            // Only the private version has buttons, so the lock screen never shows them (ACT-6).
            if (withActions) {
                for (action in actionsFor(context, notificationId, item)) builder.addAction(action)
            }
            try {
                manager.notify(tag, notificationId, builder.build())
                val ids = shown.getOrPut(tag) { ConcurrentHashMap.newKeySet() }
                // Android lists the older ones by now, so clearing finds them without this list.
                if (ids.size >= REMEMBERED_PER_CHAT) ids.clear()
                ids += notificationId
                // The chat may have opened while this was on its way. Its clearing may have run before it.
                if (VisibleChat.current() == item.chatKey) manager.cancel(tag, notificationId)
                posted++
            } catch (_: SecurityException) {
                // Permission was revoked between the check and notify.
                refused = true
            }
        }
        // A reader may have been let in between the check and the post.
        if (posted > 0 && content == NotificationContent.FULL_TEXT && allowedContent(context, content) != content) takeTextAway(context)
        for ((tag, chatKey) in touched) reconcileGroup(context, manager, tag, chatKey)
        if (posted > 0 && content == NotificationContent.HIDDEN) LockedHint.show(context)
        return NotificationPostResult(posted, permissionMissing = refused)
    }

    /**
     * Reply on a message; Approve and Decline on an approval. Each only opens the quick reply window,
     * which asks again, and Android asks for the unlock first (ACT-6, APP-2).
     * Helper asks are QUESTION items here because /api/state's bots and tasks carry no approval id:
     * they get no buttons and their tap opens the helper's chat, where the card is whole.
     */
    private fun actionsFor(context: Context, notificationId: Int, item: PendingNotification): List<Notification.Action> =
        when (item.kind) {
            NotificationKind.MESSAGE -> listOf(quickAction(context, notificationId, item, QuickAction.REPLY, R.string.reply, R.drawable.ic_reply))
            NotificationKind.APPROVAL -> listOf(
                quickAction(context, notificationId, item, QuickAction.APPROVE, R.string.notif_action_approve, R.drawable.ic_check),
                quickAction(context, notificationId, item, QuickAction.DECLINE, R.string.notif_action_decline, R.drawable.ic_close),
            )
            // A question has choices. They are read in the full chat.
            NotificationKind.QUESTION -> emptyList()
        }

    private fun quickAction(
        context: Context,
        notificationId: Int,
        item: PendingNotification,
        action: QuickAction,
        @StringRes label: Int,
        @DrawableRes icon: Int,
    ): Notification.Action {
        val intent = Intent(context, QuickReplyActivity::class.java).apply {
            data = QuickReplyLogic.dataUri(notificationId, item.chatKey, item.id, action).toUri()
            putExtra(QuickReplyLogic.EXTRA_CHAT_ID, item.chatKey)
            putExtra(QuickReplyLogic.EXTRA_ITEM_ID, item.id)
        }
        val pending = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), pending)
            .setAuthenticationRequired(true)
            .setContextual(false)
            .build()
    }

    fun postPaused(context: Context): Boolean {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        NotificationChannels.ensure(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pending = PendingIntent.getActivity(
            context,
            2,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, NotificationChannels.SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(context.getString(R.string.notif_service_title))
            .setContentText(context.getString(R.string.notif_paused_text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
        return try {
            manager.notify(PAUSED_ID, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun ensureChannels(context: Context) = NotificationChannels.ensure(context)

    /** Notifications this process posted, by tag. Android may not list a fresh one yet. */
    private val shown = ConcurrentHashMap<String, MutableSet<Int>>()

    /**
     * Cancels posted approvals/questions that a successful poll found no longer open (M11).
     * Uses the deterministic tag and number plus AlertStore's persisted list, never RAM alone,
     * so a process restart before the laptop answer still withdraws.
     */
    fun withdraw(context: Context, items: List<PostedItem>) {
        if (items.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val byTag = LinkedHashMap<String, Pair<String, MutableList<PostedItem>>>()
        for (item in items) {
            val tag = tagFor(context, item.chatKey)
            val entry = byTag.getOrPut(tag) { Pair(item.chatKey, mutableListOf()) }
            entry.second += item
        }
        for ((tag, pair) in byTag) {
            val (chatKey, list) = pair
            for (item in list) {
                val id = notificationId(item.kind, item.id)
                manager.cancel(tag, id)
                shown[tag]?.remove(id)
            }
            reconcileGroup(context, manager, tag, chatKey)
        }
    }

    /** Takes Nod's words out of what is already shown, when another app starts to read notifications. */
    fun takeTextAway(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = runCatching { manager.activeNotifications }.getOrNull() ?: return
        for (each in active) {
            // Only what may carry words has a public version, and that one says the kind.
            val plain = each.notification.publicVersion ?: continue
            val same = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT).all {
                "${each.notification.extras.getCharSequence(it)}" == "${plain.extras.getCharSequence(it)}"
            }
            if (same) continue
            val bare = Notification.Builder.recoverBuilder(context, each.notification)
                .setContentTitle(plain.extras.getCharSequence(Notification.EXTRA_TITLE))
                .setContentText(plain.extras.getCharSequence(Notification.EXTRA_TEXT))
                .setOnlyAlertOnce(true)
                .build()
            runCatching { manager.notify(each.tag, each.id, bare) }
        }
    }

    fun cancelPaused(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(PAUSED_ID)
    }

    /** Takes away what was posted for a chat, once the owner has it open. */
    fun clearChat(context: Context, chatKey: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val tag = tagFor(context, chatKey)
        shown.remove(tag)?.forEach { manager.cancel(tag, it) }
        manager.cancel(tag, SUMMARY_ID)
        val active = runCatching { manager.activeNotifications }.getOrNull() ?: return
        for (each in active) {
            if (each.tag == tag) manager.cancel(each.tag, each.id)
        }
    }

    /**
     * Keeps a silent, content-free group summary up while the chat has two or more children, and
     * removes it below two (so it vanishes with the last child). Read from Android's active list,
     * not from process memory, so withdrawing after a restart sees the real children.
     */
    private fun reconcileGroup(context: Context, manager: NotificationManager, tag: String, chatKey: String) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        try {
            val active = runCatching { manager.activeNotifications }.getOrNull() ?: return
            var children = 0
            var summaryPresent = false
            for (each in active) {
                if (each.tag != tag) continue
                if (each.id == SUMMARY_ID) summaryPresent = true else children++
            }
            if (children >= 2) {
                if (!summaryPresent) manager.notify(tag, SUMMARY_ID, groupSummaryNotification(context, chatKey))
            } else {
                manager.cancel(tag, SUMMARY_ID)
            }
        } catch (_: SecurityException) {
            // Permission revoked between check and notify/cancel.
        }
    }

    private fun groupSummaryNotification(context: Context, chatKey: String): Notification {
        val tag = tagFor(context, chatKey)
        val intent = Intent(context, NotificationRouterActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            data = QuickReplyLogic.tapUri(SUMMARY_ID, chatKey, "group-summary").toUri()
            putExtra(NotificationRouting.EXTRA_CHAT_ID, chatKey)
        }
        val pending = PendingIntent.getActivity(
            context,
            SUMMARY_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(context, NotificationChannels.SUMMARIES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(context.getString(R.string.notif_group_title))
            .setContentText(context.getString(R.string.notif_generic_text))
            .setContentIntent(pending)
            .setGroup(tag)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
    }

    /**
     * Groups a chat's notifications. Apps that may read notifications see the tag, so it is
     * keyed with this install's own random value: it neither names the chat nor can be matched to one.
     */
    internal fun tagFor(context: Context, chatKey: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(NotificationState.tagSalt(context), "HmacSHA256"))
        val digest = mac.doFinal(chatKey.toByteArray(Charsets.UTF_8))
        return "chat-" + digest.take(8).joinToString("") { "%02x".format(it) }
    }
}

/** One poll against /api/state; returns the decision or null when unreachable/invalid. */
object NodPoller {
    private val lock = Any()

    /** [widgetRound] is [NodWidget.round] from before [settings] were read. */
    fun poll(context: Context, settings: AppSettings, widgetRound: Int): NotificationDecision? {
        // Without the constant connection nothing else notices a new reader, and it must not wait for the server.
        runCatching { NotificationPoster.hideFromStrangers(context) }
        if (!settings.isValid()) return null
        val host = settings.serverHost ?: return null
        val started = TailscaleManager.ensureStarted(context, settings)
        val alerts = settings.notificationMode != NotificationMode.OFF
        if (started !is TailscaleStart.Running) {
            if (alerts && started is TailscaleStart.NeedsLogin) SignInAlert.needed(context)
            NodWidget.redraw(context)
            return null
        }
        if (alerts) SignInAlert.running(context, started.keyExpiry)
        val transport = TlsProxyTransport(host, started.proxyPort, started.credential)
        val api = NodApiClient(transport, settings.token)
        return poll(context, api, settings, widgetRound)
    }

    /** The owner's own switch decides whether Nod's quiet hours count. */
    internal fun poll(
        context: Context,
        api: NodApiClient,
        settings: AppSettings,
        widgetRound: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ): NotificationDecision? = poll(context, api, widgetRound, settings.notificationQuietHours, nowMillis)

    /**
     * [respectQuietHours] is false on the raw-api overload for callers that do not load app settings
     * (the widget's helper); the settings overload passes the owner's "Nod's quiet hours" switch.
     */
    fun poll(
        context: Context,
        api: NodApiClient,
        widgetRound: Int,
        respectQuietHours: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
    ): NotificationDecision? = synchronized(lock) {
        val cleared = AlertStore.cleared.get()
        // Without the constant connection nothing else notices a new reader, and it must not wait for the server.
        runCatching { NotificationPoster.hideFromStrangers(context) }
        val state = try {
            api.state()
        } catch (_: Exception) {
            NodWidget.redraw(context)
            return null
        }
        if (cleared != AlertStore.cleared.get()) return null
        NotificationState.recordLastChecked(context, nowMillis)
        val store = AlertStore(context)
        val decision = NotificationLogic.decide(store.load(), state)
        NodWidget.update(context, state, round = widgetRound)
        runCatching { LiveTask.update(context, state.tasks) }
        val quiet = if (respectQuietHours && decision.items.any { it.kind == NotificationKind.MESSAGE }) {
            runCatching {
                val prefs = QuietPrefsStore(context).preferences(nowMillis) { api.preferences() }
                prefs != null && QuietHours.isQuiet(prefs, Instant.ofEpochMilli(nowMillis))
            }.getOrDefault(false)
        } else {
            false
        }
        // Written down only after it was posted: better twice than never.
        val posted = runCatching { NotificationPoster.post(context, decision, quiet = quiet) }.getOrNull()
        if (posted != null && cleared == AlertStore.cleared.get()) {
            // What needs the owner is shown once notifications are allowed again. Messages from back then are not.
            val next = if (posted.permissionMissing) NotificationLogic.stillToShow(decision) else decision.next
            runCatching { store.save(next) }
            NotificationState.setHeldBack(context, posted.permissionMissing && next != decision.next)
        }
        LockedHint.clearWhenUnlocked(context)
        // Only after a full, successful /api/state answer. Failed polls never touch the shade.
        runCatching { NotificationPoster.withdraw(context, decision.withdraw) }
        decision
    }
}

/** Shows what waited for the permission as soon as the app is back in front, not only with the next check. */
object HeldBackAlerts {
    fun showIfAllowed(context: Context, poll: (Context) -> Unit = ::check): Thread? {
        val allowed = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!allowed || !NotificationState.isHeldBack(context)) return null
        val app = context.applicationContext
        return Thread { runCatching { poll(app) } }.also { it.start() }
    }

    private fun check(context: Context) {
        val settings = SettingsStore(context).load() ?: return
        if (settings.notificationMode != NotificationMode.OFF) NodPoller.poll(context, settings, NodWidget.round)
    }
}

class NotificationScheduler(
    private val context: Context,
    private val loadSettings: () -> AppSettings? = { SettingsStore(context).load() },
) {
    fun applySaved(): Boolean {
        val settings = loadSettings() ?: return false
        if (!settings.isValid()) return false
        apply(settings.notificationMode)
        return true
    }

    fun apply(mode: NotificationMode) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs?.cancel(JOB_ID)
        when (mode) {
            NotificationMode.INSTANT -> {
                val started = runCatching {
                    context.startForegroundService(Intent(context, NotificationService::class.java))
                }.isSuccess
                NotificationState.setInstantPaused(context, !started)
                // Every 15 minutes the job looks whether the service still runs (RES-10). Where Android refused
                // it, the job's own checks stand in until the app is opened.
                schedulePeriodic(jobs)
                if (!started) NotificationPoster.postPaused(context)
            }
            NotificationMode.EVERY_15_MINUTES -> {
                context.stopService(Intent(context, NotificationService::class.java))
                resumed()
                schedulePeriodic(jobs)
            }
            NotificationMode.OFF -> {
                context.stopService(Intent(context, NotificationService::class.java))
                resumed()
            }
        }
    }

    /** Android refused to let the service run. The 15-minute checks stand in until the app is opened. */
    fun applyAfterRefusal() {
        NotificationState.setInstantPaused(context, true)
        schedulePeriodic(context.getSystemService(JobScheduler::class.java))
    }

    /** The watchdog. False when the service neither runs nor starts, so the caller has to check by itself. */
    fun keepInstant(): Boolean {
        if (NotificationService.alive) return true
        val started = runCatching {
            context.startForegroundService(Intent(context, NotificationService::class.java))
        }.isSuccess
        if (started) NotificationState.setInstantPaused(context, false)
        if (!started && !NotificationState.isInstantPaused(context)) {
            NotificationState.setInstantPaused(context, true)
            NotificationPoster.postPaused(context)
        }
        return started
    }

    private fun schedulePeriodic(jobs: JobScheduler?) {
        jobs?.cancel(JOB_ID)
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, NotificationJobService::class.java))
            .setPeriodic(NotificationPolicy.POLL_INTERVAL_MILLIS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        jobs?.schedule(info)
    }

    fun cancel() {
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        context.stopService(Intent(context, NotificationService::class.java))
        resumed()
    }

    private fun resumed() {
        NotificationState.setInstantPaused(context, false)
        NotificationPoster.cancelPaused(context)
    }

    companion object {
        const val JOB_ID = 4201
    }
}

class NotificationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private val statusMachine = LoopStatusMachine()
    private val reconnect = ReconnectControl()
    private var networkWatch: NetworkWatch? = null
    @Volatile private var session: NetCall? = null
    private val listeners = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            scope.launch { NotificationPoster.hideFromStrangers(this@NotificationService) }
        }
    }
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = LockedHint.clear(context)
    }
    private val reporter by lazy {
        LoopStatusReporter(initial = LoopStatus.Connecting) { status ->
            NotificationState.saveLoopStatus(this, status)
            runCatching {
                val manager = getSystemService(NotificationManager::class.java)
                manager?.notify(FOREGROUND_ID, NotificationPoster.serviceNotification(this, status))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        alive = true
        NotificationPoster.ensureChannels(this)
        contentResolver.registerContentObserver(OtherListeners.setting, false, listeners)
        registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_PRESENT))
        networkWatch = NetworkWatch(this, onAvailable = ::networkChanged).also { it.start() }
    }

    /** What was open leads through the old network. Without this it would hang until its time limit. */
    private fun networkChanged() {
        reconnect.networkAvailable()
        Tunnels.shared.clear()
        session?.cancel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires a foreground service to show a persistent notification.
        // This one stays low importance and carries no message content.
        val allowed = runCatching {
            startForeground(
                FOREGROUND_ID,
                NotificationPoster.serviceNotification(this, statusMachine.status),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        }.isSuccess
        if (!allowed) {
            stopSelf()
            NotificationScheduler(this).applyAfterRefusal()
            NotificationPoster.postPaused(this)
            return START_NOT_STICKY
        }
        NotificationPoster.cancelPaused(this)
        if (loop?.isActive == true) return START_STICKY
        loop = scope.launch { runLoop() }
        return START_STICKY
    }

    private suspend fun runLoop() {
        val store = SettingsStore(this)
        while (scope.isActive) {
            val settings = store.load() ?: break
            if (!settings.isValid() || settings.notificationMode != NotificationMode.INSTANT) break
            val host = settings.serverHost ?: break
            when (val started = TailscaleManager.recheck(this, settings)) {
                is TailscaleStart.NeedsLogin -> {
                    SignInAlert.needed(this)
                    statusMachine.needsLogin()
                    reporter.report(statusMachine.status)
                    val wait = NotificationPolicy.reconnectDelayMillis(reconnect.attempt.get())
                    reconnect.attempt.set((reconnect.attempt.get() + 1).coerceAtMost(MAX_ATTEMPT))
                    reconnect.awaitBackoff(wait)
                }
                is TailscaleStart.Failed -> {
                    statusMachine.failure(System.currentTimeMillis())
                    reporter.report(statusMachine.status)
                    val wait = NotificationPolicy.reconnectDelayMillis(reconnect.attempt.get())
                    reconnect.attempt.set((reconnect.attempt.get() + 1).coerceAtMost(MAX_ATTEMPT))
                    reconnect.awaitBackoff(wait)
                }
                is TailscaleStart.Running -> {
                    val call = NetCall().also { session = it }
                    try {
                        withContext(NetCall.current.asContextElement(call)) {
                            runSession(api = apiFor(host, settings, started), settings = settings, keyExpiry = started.keyExpiry)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        statusMachine.failure(System.currentTimeMillis())
                        reporter.report(statusMachine.status)
                    }
                }
            }
        }
        stopSelf()
    }

    private fun apiFor(host: String, settings: AppSettings, started: TailscaleStart.Running): NodApiClient =
        NodApiClient(TlsProxyTransport(host, started.proxyPort, started.credential), settings.token)

    /** One Tailscale session: one immediate poll on connect, then coalesced polls driven by SSE refresh. */
    private suspend fun runSession(api: NodApiClient, settings: AppSettings, keyExpiry: String) {
        val lastPoll = AtomicLong()
        fun poll(round: Int): Boolean {
            lastPoll.set(SystemClock.elapsedRealtime())
            SignInAlert.running(this, keyExpiry)
            // The owner may have changed the quiet hours' switch since this connection began.
            val now = runCatching { SettingsStore(this).load() }.getOrNull() ?: settings
            return NodPoller.poll(this, api, now, round) != null
        }
        val coalescer = PollCoalescer(
            pauseMillis = POLL_COALESCE_PAUSE_MILLIS,
            pauseNow = { if (getSystemService(PowerManager::class.java).isInteractive) POLL_COALESCE_PAUSE_MILLIS else SCREEN_OFF_PAUSE_MILLIS },
            poll = { round ->
                val ok = poll(round)
                if (ok) statusMachine.connected() else statusMachine.failure(System.currentTimeMillis())
                reporter.report(statusMachine.status)
            },
        )
        try {
            coroutineScope {
                val consumer = launch { coalescer.run() }
                // A frame lost on the way would otherwise stay lost until the next one (RES-7).
                val catchUp = launch {
                    pollWhenQuiet(CATCH_UP_MILLIS, { SystemClock.elapsedRealtime() - lastPoll.get() }) { coalescer.trigger(NodWidget.round) }
                }
                try {
                    // GET /api/events has no replay. Reload state after every connect or reconnect.
                    val firstOk = poll(NodWidget.round)
                    if (firstOk) {
                        reconnect.attempt.set(0)
                        statusMachine.connected()
                    } else {
                        statusMachine.failure(System.currentTimeMillis())
                    }
                    reporter.report(statusMachine.status)
                    api.streamEvents(keepGoing = { scope.isActive }) { event ->
                        if (event.optString("type", "") == "refresh") {
                            statusMachine.connected()
                            reporter.report(statusMachine.status)
                            coalescer.trigger(NodWidget.round)
                        }
                    }
                    // A cleanly closed stream is reconnected below; the next poll tells whether Nod answers.
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Reconnect with bounded backoff. Never log a token or message body.
                    statusMachine.failure(System.currentTimeMillis())
                    reporter.report(statusMachine.status)
                } finally {
                    coalescer.close()
                    consumer.cancel()
                    catchUp.cancel()
                }
            }
        } finally {
            coalescer.close()
        }
        val wait = NotificationPolicy.reconnectDelayMillis(reconnect.attempt.get())
        reconnect.attempt.set((reconnect.attempt.get() + 1).coerceAtMost(MAX_ATTEMPT))
        reconnect.awaitBackoff(wait)
    }

    override fun onDestroy() {
        alive = false
        contentResolver.unregisterContentObserver(listeners)
        unregisterReceiver(unlocked)
        networkWatch?.stop()
        networkWatch = null
        NotificationState.saveLoopStatus(this, LoopStatus.Connecting)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val FOREGROUND_ID = 2001

        /** Whether the service runs in this process. After the process ended, nothing runs. */
        @Volatile
        internal var alive = false
        private const val POLL_COALESCE_PAUSE_MILLIS = 1_000L
        private const val SCREEN_OFF_PAUSE_MILLIS = 10_000L
        private const val CATCH_UP_MILLIS = 5 * 60_000L
        private const val MAX_ATTEMPT = 30
    }
}

class NotificationJobService : JobService() {
    companion object {
        @VisibleForTesting
        @Volatile
        internal var testPoll: (() -> Boolean)? = null
    }

    private class RunningJob {
        @Volatile var stopped = false
        @Volatile var worker: Thread? = null
    }

    private val lock = Any()
    private var active: RunningJob? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val run = RunningJob()
        val previous = synchronized(lock) {
            val old = active
            active = run
            old
        }
        previous?.let {
            it.stopped = true
            it.worker?.interrupt()
        }
        val thread = Thread {
            val ok = runJobWork()
            // Never call jobFinished after onStopJob or for a replaced run: Android drops stale calls.
            synchronized(lock) {
                val isCurrent = active === run
                if (isCurrent) active = null
                if (isCurrent && !run.stopped) {
                    runCatching { jobFinished(params, !ok) }
                }
            }
        }
        run.worker = thread
        thread.start()
        return true
    }

    private fun runJobWork(): Boolean {
        testPoll?.let { override ->
            return runCatching { override() }.getOrDefault(false)
        }
        return try {
            val settings = SettingsStore(this).load()
            if (settings?.notificationMode == NotificationMode.INSTANT && NotificationScheduler(this).keepInstant()) {
                true
            } else if (settings != null && NotificationPolicy.checksInJob(settings.notificationMode)) {
                NodPoller.poll(this, settings, NodWidget.round) != null
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val toStop = synchronized(lock) {
            val current = active
            active = null
            current?.stopped = true
            current
        }
        toStop?.worker?.interrupt()
        return true
    }
}
