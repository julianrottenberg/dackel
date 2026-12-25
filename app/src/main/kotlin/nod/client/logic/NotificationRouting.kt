package nod.client.logic

import java.util.concurrent.atomic.AtomicReference

/** The routing decision for a notification tap. Only the non-exported router reads the extra (APP-1). */
object NotificationRouting {
    const val EXTRA_CHAT_ID = "chat_id"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_STOP = "stop"

    fun chatKey(extra: String?): String? = extra?.takeIf { it.isNotBlank() }

    /** The key a chat's notifications carry: the helper's id, or "main" for Nod's own chat. */
    fun chatKeyOf(botId: String?): String = botId?.takeIf { it.isNotBlank() } ?: NotificationLogic.MAIN_CHAT
}

/**
 * The chat on the screen while the app is in front. Its new messages need no notification,
 * because the owner is reading them. Process memory only.
 */
object VisibleChat {
    private val shown = AtomicReference<String?>(null)

    fun show(chatKey: String) = shown.set(chatKey)

    fun hide(chatKey: String) {
        shown.compareAndSet(chatKey, null)
    }

    fun current(): String? = shown.get()
}

/** Carries the chat key from the router to MainActivity inside the app process. */
object PendingChat {
    private val pending = AtomicReference<String?>(null)

    fun set(chatKey: String?) {
        // The last tap counts, also when the app has not looked since the one before.
        PendingShortcut.clear()
        PendingTask.clear()
        pending.set(NotificationRouting.chatKey(chatKey))
    }

    fun take(): String? = pending.getAndSet(null)

    internal fun clear() = pending.set(null)
}

/** A tap on the notification of a followed task. With [stop], the page asks whether to stop it. */
data class TaskTap(val id: String, val stop: Boolean)

object PendingTask {
    private val pending = AtomicReference<TaskTap?>(null)

    fun set(tap: TaskTap) {
        PendingChat.clear()
        PendingShortcut.clear()
        pending.set(tap)
    }

    fun take(): TaskTap? = pending.getAndSet(null)

    internal fun clear() = pending.set(null)
}
