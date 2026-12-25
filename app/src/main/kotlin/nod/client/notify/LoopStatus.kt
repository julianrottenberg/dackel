package nod.client.notify

import android.content.Context
import android.text.format.DateUtils
import nod.client.R

/** What the running notification loop knows about reaching Nod. */
sealed interface LoopStatus {
    data object Connecting : LoopStatus
    data object Connected : LoopStatus
    data class NotReachable(val sinceMillis: Long) : LoopStatus
    data object NeedsTailscaleLogin : LoopStatus
}

/** Keeps "not reachable since" anchored to when the outage began, not to each failed retry. */
class LoopStatusMachine(initial: LoopStatus = LoopStatus.Connecting) {
    var status: LoopStatus = initial
        private set

    @Synchronized
    fun needsLogin() {
        status = LoopStatus.NeedsTailscaleLogin
    }

    @Synchronized
    fun connecting() {
        status = LoopStatus.Connecting
    }

    @Synchronized
    fun failure(nowMillis: Long) {
        if (status !is LoopStatus.NotReachable) status = LoopStatus.NotReachable(nowMillis)
    }

    @Synchronized
    fun connected() {
        status = LoopStatus.Connected
    }
}

/** Updates the foreground notification only when its text or state actually changed. */
class LoopStatusReporter(initial: LoopStatus? = null, private val publish: (LoopStatus) -> Unit) {
    private var last: LoopStatus? = initial

    @Synchronized
    fun report(status: LoopStatus) {
        if (status != last) {
            last = status
            publish(status)
        }
    }
}

object LoopStatusText {
    fun text(context: Context, status: LoopStatus): String = when (status) {
        LoopStatus.Connecting -> context.getString(R.string.notify_loop_connecting)
        LoopStatus.Connected -> context.getString(R.string.notif_service_text)
        is LoopStatus.NotReachable -> context.getString(R.string.notify_loop_unreachable_since, clock(context, status.sinceMillis))
        LoopStatus.NeedsTailscaleLogin -> context.getString(R.string.notify_loop_needs_login)
    }

    /** The time as the phone writes it, with the date when it was not today. */
    fun clock(context: Context, atMillis: Long): String = DateUtils.formatDateTime(
        context,
        atMillis,
        if (DateUtils.isToday(atMillis)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
    )
}
