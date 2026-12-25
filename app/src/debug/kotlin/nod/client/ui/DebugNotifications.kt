package nod.client.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import nod.client.logic.NotificationDecision
import nod.client.logic.NotificationKind
import nod.client.logic.PendingNotification
import nod.client.logic.SeenState
import nod.client.notify.NotificationPoster

/** Debug builds only. Release builds compile the empty stub in src/release. */
@Composable
fun DebugNotificationControls() {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) postTestNotification(context)
    }
    OutlinedButton(
        onClick = {
            if (hasNotificationPermission(context)) {
                postTestNotification(context)
            } else {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text("Send test notification") }
}

private fun postTestNotification(context: android.content.Context) {
    val item = PendingNotification(
        kind = NotificationKind.MESSAGE,
        id = "debug-test-${System.currentTimeMillis()}",
        chatKey = "main",
    )
    NotificationPoster.post(context, NotificationDecision(listOf(item), SeenState()))
}
