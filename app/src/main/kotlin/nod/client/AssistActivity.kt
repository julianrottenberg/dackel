package nod.client

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import nod.client.logic.PendingShortcut
import nod.client.logic.ShortcutRequest

/**
 * Opened by the phone's assistant button, once the owner has made this app the assistant. It does
 * what the "Voice message" shortcut does: Nod's chat opens behind the app lock and records. The
 * owner still sends it.
 *
 * Android starts it from outside, so it has to be exported. Any app could start it too. It reads
 * nothing of what it is sent, the screen's content included, and starts the microphone only while
 * this app really is the assistant (APP-1).
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PendingShortcut.set(if (isAssistant(this)) ShortcutRequest.VOICE_MESSAGE else null)
        startActivity(
            Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    companion object {
        fun isAssistant(context: Context): Boolean =
            runCatching { context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)

        /** Android lets no app ask for this role, so the owner picks it on Android's own page. */
        fun openChoice(context: Context): Boolean =
            listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                .any { runCatching { context.startActivity(Intent(it)) }.isSuccess }
    }
}
