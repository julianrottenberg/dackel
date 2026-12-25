package nod.client.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import nod.client.BuildConfig
import nod.client.logic.AppLock

/** One lock and one elapsed-realtime clock for every activity in this process. */
internal val appLock = AppLock { SystemClock.elapsedRealtime() }

/** The base of every activity: nothing lies over the app's screens unseen (APP-4, DAT-4). */
abstract class SecureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerScreenReceiver(applicationContext)
        window.setHideOverlayWindows(true)
        setRecentsScreenshotEnabled(false)
        blockScreenshots(true)
        // Neither an autofill service nor the system's text collection gets what is on the screen (APP-7).
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }

    /** Debug builds can always be photographed: their tests are judged by pictures. */
    fun blockScreenshots(block: Boolean) {
        val flag = if (block && !BuildConfig.DEBUG) WindowManager.LayoutParams.FLAG_SECURE else 0
        window.setFlags(flag, WindowManager.LayoutParams.FLAG_SECURE)
    }

    private var showsPages = false

    /** Only for a lock that went away before its page was drawn. The old page never comes back while the app is locked. */
    private val uncover = object : Runnable {
        override fun run() {
            if (appLock.locked && showsPages) contentView().postDelayed(this, 1_000L) else contentView().alpha = 1f
        }
    }

    private fun contentView(): View = findViewById(android.R.id.content)

    /** The composition reports what it drew last: the app's pages, or a cover with nothing of the owner's on it. */
    fun drawn(covered: Boolean) {
        showsPages = !covered
        contentView().apply {
            removeCallbacks(uncover)
            alpha = 1f
        }
    }

    override fun onStart() {
        super.onStart()
        appLock.activityStarted()
        // The lock engaged while nothing was drawn. The old page stays invisible until the lock page is there.
        if (appLock.locked && showsPages) contentView().alpha = 0f
        if (contentView().alpha == 0f) uncover.run()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) clearCopiedIfOwed(this)
    }

    override fun onStop() {
        contentView().removeCallbacks(uncover)
        appLock.activityStopped(isChangingConfigurations)
        super.onStop()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED != 0) return true
        appLock.touch()
        return super.dispatchTouchEvent(event)
    }

    override fun onUserInteraction() {
        appLock.touch()
        super.onUserInteraction()
    }

    private fun registerScreenReceiver(context: Context) {
        val app = System.identityHashCode(context)
        if (registeredFor == app) return
        ContextCompat.registerReceiver(
            context,
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        appLock.engaged = { clearCopied(context) }
        registeredFor = app
    }

    private companion object {
        private var registeredFor = 0
        private val handler = Handler(Looper.getMainLooper())
        private val check = Runnable { appLock.check() }

        init {
            appLock.deadlineChanged = ::scheduleCheck
        }

        private fun scheduleCheck() {
            handler.removeCallbacks(check)
            val deadline = appLock.nextCheck ?: return
            handler.postDelayed(check, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        }

        private val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // A frozen app only gets the last of the two. The screen was off in both cases.
                if (intent.action == Intent.ACTION_SCREEN_OFF || intent.action == Intent.ACTION_SCREEN_ON) appLock.screenOff()
            }
        }
    }
}
