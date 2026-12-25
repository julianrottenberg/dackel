package nod.client.logic

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import nod.client.data.AppSettings
import nod.client.data.LockAfter

/** The process-wide lock rules. The activity supplies an elapsed-realtime clock. */
class AppLock(private val clock: () -> Long) {
    var locked by mutableStateOf(true)
        private set

    /** The next elapsed-realtime deadline, or null when no timer is needed. */
    var nextCheck by mutableStateOf<Long?>(null)
        private set

    internal var deadlineChanged: (() -> Unit)? = null

    /** Runs each time the app locks after it was open. */
    internal var engaged: (() -> Unit)? = null

    private var settingsSeen = false
    private var protecting = false
    private var after = LockAfter.FIVE_MINUTES
    private var started = 0
    private var backgroundSince: Long? = null
    private var lastTouch = clock()
    private var configurationChange = false
    private var promptOpen = false
    private var promptEnded: Long? = null

    /** One automatic prompt belongs to one return to the locked app. Turning the phone is no return. */
    var unlockAsked by mutableStateOf(false)
        private set

    fun markUnlockAsked() {
        unlockAsked = true
    }

    fun promptStarted(): Boolean {
        if (promptOpen) return false
        promptOpen = true
        return true
    }

    fun promptFinished() {
        promptOpen = false
        promptEnded = clock()
    }

    /** Settings and the phone's screen lock decide whether the app may lock. */
    fun configure(settings: AppSettings?, deviceSecure: Boolean, sampleMode: Boolean) {
        if (settings == null) return
        val first = !settingsSeen
        val nextProtecting = settings.isValid() && settings.lockAfter != LockAfter.NEVER && deviceSecure && !sampleMode
        val changed = after != settings.lockAfter
        settingsSeen = true
        after = settings.lockAfter
        if (!nextProtecting) {
            locked = false
            backgroundSince = null
        } else if (!first && !protecting) {
            // Finishing setup or turning the feature on must not cover the screen at once.
            locked = false
            lastTouch = clock()
            if (started == 0) backgroundSince = lastTouch
        }
        protecting = nextProtecting
        if (changed) check() else updateDeadline()
    }

    fun activityStarted() {
        if (started == 0) {
            if (locked && !configurationChange && !comesFromPrompt()) unlockAsked = false
            checkBackground()
            backgroundSince = null
            // Coming back in time is use, too. The time in the background had its own clock.
            lastTouch = clock()
            configurationChange = false
        }
        started++
        check()
    }

    fun activityStopped(changingConfigurations: Boolean) {
        if (started > 0) started--
        if (started == 0 && !changingConfigurations) {
            backgroundSince = clock()
            configurationChange = false
        } else if (changingConfigurations) {
            configurationChange = true
        }
        check()
    }

    fun screenOff() {
        if (protecting) engage()
    }

    /** A real touch or key press, not a timer or an intent, postpones idle locking. */
    fun touch() {
        if (protecting && !locked && started > 0) {
            lastTouch = clock()
            updateDeadline()
        }
    }

    /** The timer and activity start both use this check, including after a sleeping phone. */
    fun check() {
        if (!protecting || locked) {
            updateDeadline()
            return
        }
        val now = clock()
        val background = backgroundSince
        if (background != null && now - background >= after.millis) {
            engage()
            return
        }
        if (started > 0 && now - lastTouch >= idleMillis()) {
            engage()
            return
        }
        updateDeadline()
    }

    fun unlock() {
        val now = clock()
        locked = false
        unlockAsked = false
        lastTouch = now
        // The phone's own page for the PIN can lie over the app. Without this time, "immediately" would lock again at once.
        backgroundSince = backgroundSince?.let { now + (RETURN_MILLIS - after.millis).coerceAtLeast(0L) }
        updateDeadline()
    }

    /** Keeps one test or one process from inheriting another one's state. */
    fun reset() {
        locked = true
        unlockAsked = false
        promptOpen = false
        promptEnded = null
        nextCheck = null
        settingsSeen = false
        protecting = false
        after = LockAfter.FIVE_MINUTES
        started = 0
        backgroundSince = null
        lastTouch = clock()
        configurationChange = false
        deadlineChanged?.invoke()
    }

    private fun checkBackground() {
        val since = backgroundSince ?: return
        if (protecting && !locked && clock() - since >= after.millis) engage()
    }

    /** The phone's page for the PIN was closed without an answer. Asking again would never end. */
    private fun comesFromPrompt(): Boolean = promptOpen || promptEnded?.let { clock() - it < PROMPT_MILLIS } == true

    private fun idleMillis(): Long = if (after == LockAfter.AT_ONCE) 60_000L else after.millis

    private fun engage() {
        if (!locked) engaged?.invoke()
        locked = true
        unlockAsked = false
        nextCheck = null
        deadlineChanged?.invoke()
    }

    private fun updateDeadline() {
        if (!protecting || locked) {
            nextCheck = null
            deadlineChanged?.invoke()
            return
        }
        val now = clock()
        val background = backgroundSince?.plus(after.millis)
        val foreground = if (started > 0) lastTouch + idleMillis() else null
        nextCheck = listOfNotNull(background, foreground).minOrNull()?.coerceAtLeast(now)
        deadlineChanged?.invoke()
    }

    private companion object {
        /** How long an unlocked app may take to come back from the phone's own page. */
        const val RETURN_MILLIS = 10_000L
        const val PROMPT_MILLIS = 1_000L
    }
}
