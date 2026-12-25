package nod.client.notify

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import nod.client.MainActivity
import nod.client.logic.NotificationRouting
import nod.client.logic.PendingChat
import nod.client.logic.PendingTask
import nod.client.logic.TaskTap

/** Target of notification taps. Not exported, so no other app can start it (APP-1). */
class NotificationRouterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val task = intent?.getStringExtra(NotificationRouting.EXTRA_TASK_ID)?.takeIf { it.isNotBlank() }
        if (task != null) {
            PendingTask.set(TaskTap(task, intent.getBooleanExtra(NotificationRouting.EXTRA_STOP, false)))
        } else {
            PendingChat.set(NotificationRouting.chatKey(intent?.getStringExtra(NotificationRouting.EXTRA_CHAT_ID)))
        }
        val target = Intent.makeMainActivity(ComponentName(this, MainActivity::class.java)).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(target)
        finish()
    }
}
