package nod.client.notify

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import nod.client.MainActivity
import nod.client.data.ColorChoice
import nod.client.data.LockAfter
import nod.client.data.ThemeChoice
import nod.client.logic.PendingChat
import nod.client.logic.QuickReplyLogic
import nod.client.notify.QuickReplyModel.Phase
import nod.client.ui.AppLockScreen
import nod.client.ui.PrivateKeyboard
import nod.client.ui.QuickReplyScreen
import nod.client.ui.SecureActivity
import nod.client.ui.appLock
import nod.client.ui.isPossible
import nod.client.ui.rememberOwnerCheck
import nod.client.ui.theme.NodTheme

/**
 * What a notification's Reply, Approve and Decline open (ACT-6). Not exported: only the app's own
 * immutable PendingIntents start it (APP-1, APP-2), and Android asks for the unlock first.
 */
class QuickReplyActivity : SecureActivity() {
    private val model by viewModels<QuickReplyModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = QuickReplyLogic.request(
            intent?.dataString,
            intent?.getStringExtra(QuickReplyLogic.EXTRA_CHAT_ID),
            intent?.getStringExtra(QuickReplyLogic.EXTRA_ITEM_ID),
        )
        if (request == null) {
            finish()
            return
        }
        model.prepare()
        enableEdgeToEdge()
        setContent {
            val looks = model.looks
            val check = rememberOwnerCheck()
            val secure = check.isPossible()
            LaunchedEffect(looks, secure) { appLock.configure(looks, secure, sampleMode = false) }
            LaunchedEffect(model.prepared, looks) {
                if (model.settingsUnavailable) finish()
            }
            val lockable = looks?.isValid() == true && looks.lockAfter != LockAfter.NEVER && secure
            val locked = model.prepared && lockable && appLock.locked
            SideEffect { drawn(covered = !model.prepared || locked) }
            val dark = when (looks?.theme ?: ThemeChoice.SYSTEM) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
            }
            LaunchedEffect(model.phase) {
                when (model.phase) {
                    Phase.DONE -> finish()
                    Phase.OPEN_CHAT -> openChat()
                    else -> Unit
                }
            }
            NodTheme(darkTheme = dark, colors = looks?.colors ?: ColorChoice.PINE, pureBlack = looks?.pureBlack == true) {
                PrivateKeyboard {
                    when {
                        !model.prepared || model.settingsUnavailable -> Unit
                        locked -> AppLockScreen(appLock)
                        else -> {
                            LaunchedEffect(request) { model.start(request) }
                            QuickReplyScreen(model, onClose = ::finish)
                        }
                    }
                }
            }
        }
    }

    /** The full chat, for what needs more than a short reply. */
    private fun openChat() {
        PendingChat.set(model.request?.chatKey)
        startActivity(
            Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
