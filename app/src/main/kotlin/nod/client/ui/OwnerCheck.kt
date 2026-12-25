package nod.client.ui

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Asks the phone whether its owner holds it, with a finger, a face or the screen lock. It guards
 * what is on the screen. The Nod server does not learn about it.
 */
open class OwnerCheck internal constructor(private val context: Context) {
    private var running: CancellationSignal? = null
    private var finished: (() -> Unit)? = null

    /** Without a screen lock anyone could answer. */
    internal open val possible: Boolean
        get() = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    open fun ask(title: String, onYes: () -> Unit) {
        ask(title, onYes, {})
    }

    open fun ask(title: String, onYes: () -> Unit, onDone: () -> Unit): Boolean {
        if (!possible || running != null) return false
        val signal = CancellationSignal()
        running = signal
        finished = onDone
        val prompt = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(
            signal,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (running !== signal) return
                    running = null
                    val done = finished.also { finished = null }
                    try {
                        onYes()
                    } finally {
                        done?.invoke()
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (running !== signal) return
                    running = null
                    finished?.invoke()
                    finished = null
                }
            },
        )
        return true
    }

    internal fun stop() {
        val signal = running ?: return
        running = null
        val done = finished.also { finished = null }
        signal.cancel()
        done?.invoke()
    }
}

/** [OwnerCheck.possible], looked up again when the owner comes back from the phone's settings. */
@Composable
internal fun OwnerCheck.isPossible(): Boolean {
    var now by remember(this) { mutableStateOf(possible) }
    LifecycleResumeEffect(this) {
        now = possible
        onPauseOrDispose { }
    }
    return now
}

@Composable
internal fun rememberOwnerCheck(): OwnerCheck {
    val context = LocalContext.current
    val check = remember(context) { OwnerCheck(context) }
    DisposableEffect(check) { onDispose { check.stop() } }
    return check
}
