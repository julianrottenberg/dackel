package nod.client.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import nod.client.R
import nod.client.ShortcutRouterActivity
import nod.client.logic.ShortcutRequest

/** The long-press shortcuts on the app icon. They only open screens; nothing is sent from them. */
object AppShortcuts {
    fun publish(context: Context, tasksTab: Boolean) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val shortcuts = ShortcutRequest.offered(tasksTab).mapIndexed { rank, request ->
            ShortcutInfo.Builder(context, request.id)
                .setShortLabel(context.getString(label(request)))
                .setIcon(Icon.createWithResource(context, icon(request)))
                .setRank(rank)
                .setIntent(Intent(context, ShortcutRouterActivity::class.java).setAction(request.action))
                .build()
        }
        runCatching { manager.dynamicShortcuts = shortcuts }
    }

    fun clear(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching { manager.removeAllDynamicShortcuts() }
    }

    private fun label(request: ShortcutRequest): Int = when (request) {
        ShortcutRequest.NEW_MESSAGE -> R.string.shortcut_new_message
        ShortcutRequest.VOICE_MESSAGE -> R.string.shortcut_voice_message
        ShortcutRequest.TASKS -> R.string.tab_tasks
    }

    private fun icon(request: ShortcutRequest): Int = when (request) {
        ShortcutRequest.NEW_MESSAGE -> R.drawable.shortcut_edit
        ShortcutRequest.VOICE_MESSAGE -> R.drawable.shortcut_mic
        ShortcutRequest.TASKS -> R.drawable.shortcut_tasks
    }
}
