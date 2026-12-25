package nod.client.logic

import java.util.concurrent.atomic.AtomicReference

/** What a long press on the app icon can ask for. None of them sends anything. */
enum class ShortcutRequest(val action: String, val id: String) {
    NEW_MESSAGE("nod.client.shortcut.NEW_MESSAGE", "new-message"),
    VOICE_MESSAGE("nod.client.shortcut.VOICE_MESSAGE", "voice-message"),
    TASKS("nod.client.shortcut.TASKS", "tasks"),
    ;

    companion object {
        /** Only the three fixed actions mean anything. Everything else opens the app as usual. */
        fun of(action: String?): ShortcutRequest? = entries.firstOrNull { it.action == action }

        /** The shortcuts to offer. Tasks only while its tab is in the bottom bar. */
        fun offered(tasksTab: Boolean): List<ShortcutRequest> =
            entries.filter { it != TASKS || tasksTab }
    }
}

/** Carries a shortcut from the non-exported router to MainActivity inside the app process (APP-1). */
object PendingShortcut {
    private val pending = AtomicReference<ShortcutRequest?>(null)

    fun set(request: ShortcutRequest?) {
        PendingChat.clear()
        PendingTask.clear()
        pending.set(request)
    }

    fun take(): ShortcutRequest? = pending.getAndSet(null)

    internal fun clear() = pending.set(null)
}
