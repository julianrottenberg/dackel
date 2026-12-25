package nod.client

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import nod.client.logic.ShortcutRequest

/**
 * "Voice message" in the quick settings. It does what the app icon's shortcut of that name does:
 * it opens Nod's chat, behind the app lock, and starts the recording. The owner still sends it.
 * Only the system can bind to it (APP-1).
 */
class VoiceTileService : TileService() {
    override fun onStartListening() {
        // It is a button, not a switch, so it never looks turned on.
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    /**
     * On a locked phone Android asks for the PIN first and opens the app after it. Android keeps that
     * wish itself; what [unlockAndRun] is given is lost when the tile is unbound before the PIN is in.
     */
    override fun onClick() = startActivityAndCollapse(target(this))

    companion object {
        internal fun target(context: Context): PendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(ShortcutRequest.VOICE_MESSAGE.action).setClass(context, ShortcutRouterActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Asks Android to add the tile. Android shows its own question first. [onFailed] runs when it cannot ask. */
        fun askToAdd(context: Context, onFailed: () -> Unit) {
            val asked = runCatching {
                context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                    ComponentName(context, VoiceTileService::class.java),
                    context.getString(R.string.tile_voice),
                    Icon.createWithResource(context, R.drawable.ic_mic),
                    context.mainExecutor,
                ) { result -> if (result >= StatusBarManager.TILE_ADD_REQUEST_ERROR_MISMATCHED_PACKAGE) onFailed() }
            }
            if (asked.isFailure) onFailed()
        }
    }
}
