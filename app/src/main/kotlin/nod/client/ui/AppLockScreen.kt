package nod.client.ui

import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import androidx.compose.ui.unit.dp
import nod.client.R
import nod.client.logic.AppLock
import nod.client.logic.FaceMood
import nod.client.ui.components.AppFace
import nod.client.ui.components.EmptyPage
import nod.client.ui.components.MainButton

/** A cover with no app content. Unlocking opens the state that was underneath it. */
@Composable
internal fun AppLockScreen(lock: AppLock = appLock, check: OwnerCheck = rememberOwnerCheck()) {
    val possible = check.isPossible()
    val title = stringResource(R.string.lock_screen_title)
    val ask = {
        if (possible && lock.promptStarted()) {
            val started = check.ask(title, onYes = lock::unlock, onDone = lock::promptFinished)
            if (!started) lock.promptFinished()
        }
    }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lock, check) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            // The lock can engage because the screen went dark. Then the question waits for the way back.
            if (lock.locked && !lock.unlockAsked && context.getSystemService(PowerManager::class.java)?.isInteractive != false) {
                lock.markUnlockAsked()
                ask()
            }
        }
    }
    EmptyPage(
        mood = FaceMood.ASLEEP,
        face = { AppFace(working = false, size = 120.dp) },
        title = title,
        text = stringResource(R.string.lock_screen_text),
    ) {
        MainButton(stringResource(R.string.lock_unlock), onClick = ask, enabled = possible)
    }
}
