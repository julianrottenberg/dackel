package nod.client.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import nod.client.data.AppSettings
import nod.client.data.SettingsStore

/** Brings the notifications back after a restart of the phone (first unlock) and after an update of the app. */
class BootReceiver internal constructor(private val load: (Context) -> AppSettings?) : BroadcastReceiver() {
    @Suppress("unused") // Android makes it.
    constructor() : this({ SettingsStore(it).load() })

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        NotificationScheduler(context) { load(context) }.applySaved()
    }
}
