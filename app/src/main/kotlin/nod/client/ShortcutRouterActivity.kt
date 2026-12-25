package nod.client

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import nod.client.logic.PendingShortcut
import nod.client.logic.ShortcutRequest

/**
 * Target of the app icon's shortcuts. Not exported, so only this app's own shortcuts, which the
 * launcher starts as this app, can reach it (APP-1). It reads the action and nothing else.
 */
class ShortcutRouterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PendingShortcut.set(ShortcutRequest.of(intent?.action))
        val target = Intent.makeMainActivity(ComponentName(this, MainActivity::class.java)).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(target)
        finish()
    }
}
