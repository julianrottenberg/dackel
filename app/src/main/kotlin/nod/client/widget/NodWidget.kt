package nod.client.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.annotation.VisibleForTesting
import nod.client.R
import nod.client.ShortcutRouterActivity
import nod.client.data.SettingsStore
import nod.client.logic.ShortcutRequest
import nod.client.model.AppState

enum class WidgetState { NOT_SET_UP, NO_NUMBERS, NUMBERS }

/**
 * The widget's numbers come only from a state the app already got. It shows its mark, the two
 * numbers, their age and nothing from Nod's chats. One lock keeps store changes and drawing in order.
 */
object NodWidget {
    private val lock = Any()
    private val BASE = SizeF(0f, 0f)
    private val WIDE = SizeF(250f, 110f)

    /** Tests have no Android Keystore, so they can say whether the app is set up. */
    @VisibleForTesting
    internal var testSetUp: Boolean? = null

    /** Which server's numbers may be stored. Read it before the state is asked for, and hand it to [update]. */
    @Volatile
    var round = 0
        private set

    fun update(context: Context, state: AppState, now: Long = System.currentTimeMillis(), round: Int = this.round) {
        runCatching {
            synchronized(lock) {
                if (round != this.round) return
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, NodWidgetProvider::class.java))
                // Reading the settings needs the key store, so it comes after the cheap question.
                if (ids.isEmpty() || !isSetUp(context)) return
                val counts = WidgetCounts.from(state)
                val store = WidgetStore(context)
                val saved = store.load()
                val changed = saved == null || saved.waiting != counts.waiting || saved.open != counts.open
                val due = saved == null || now - saved.updatedAt > WidgetCounts.UPDATE_AFTER_MILLIS
                if (!changed && !due) return
                val snapshot = WidgetSnapshot(counts.waiting, counts.open, now)
                store.save(snapshot)
                val views = views(context, snapshot, WidgetState.NUMBERS, now)
                for (id in ids) manager.updateAppWidget(id, views)
            }
        }
    }

    /** The server is gone: no stored numbers stay behind, and every widget says so. */
    fun forget(context: Context) {
        runCatching {
            synchronized(lock) {
                round++
                WidgetStore(context).clear()
                redraw(context)
            }
        }
    }

    /** Redraws placed widgets from the stored numbers, without a network request. */
    internal fun refresh(context: Context, manager: AppWidgetManager, ids: IntArray) {
        runCatching {
            synchronized(lock) {
                if (ids.isEmpty()) return
                val snapshot = WidgetStore(context).load()
                val state = when {
                    snapshot != null -> WidgetState.NUMBERS
                    isSetUp(context) -> WidgetState.NO_NUMBERS
                    else -> WidgetState.NOT_SET_UP
                }
                val views = views(context, snapshot, state, System.currentTimeMillis())
                for (id in ids) manager.updateAppWidget(id, views)
            }
        }
    }

    /** Asks the home screen to place a widget. It shows its own question first. */
    fun askToPlace(context: Context): Boolean = runCatching {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        manager.isRequestPinAppWidgetSupported &&
            manager.requestPinAppWidget(ComponentName(context, NodWidgetProvider::class.java), null, null)
    }.getOrDefault(false)

    /** A poll that did not reach the server still lets old numbers show their age. */
    internal fun redraw(context: Context) {
        runCatching {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, NodWidgetProvider::class.java))
            if (ids.isNotEmpty()) refresh(context, manager, ids)
        }
    }

    internal fun bind(
        context: Context,
        layoutRes: Int,
        snapshot: WidgetSnapshot?,
        state: WidgetState,
        now: Long,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, layoutRes)
        val small = layoutRes == R.layout.widget_small
        val old = snapshot != null && snapshot.isOld(now)
        val primary = if (old) R.color.widget_old else R.color.widget_primary
        val secondary = if (old) R.color.widget_old else R.color.widget_secondary
        fun textColor(viewId: Int, @ColorRes color: Int) {
            views.setColor(viewId, "setTextColor", color)
        }
        when (state) {
            WidgetState.NOT_SET_UP, WidgetState.NO_NUMBERS -> {
                val words = context.getString(
                    if (state == WidgetState.NOT_SET_UP) R.string.widget_not_set_up else R.string.widget_no_numbers,
                )
                views.setViewVisibility(R.id.widget_metrics, View.GONE)
                views.setViewVisibility(R.id.widget_state, View.VISIBLE)
                if (!small) views.setViewVisibility(R.id.widget_updated, View.GONE)
                views.setTextViewText(R.id.widget_state, words)
                textColor(R.id.widget_state, primary)
                views.setContentDescription(R.id.widget_root, words)
            }
            WidgetState.NUMBERS -> {
                val counts = snapshot ?: WidgetSnapshot(0, 0, now)
                val calls = !old && counts.waiting > 0
                views.setViewVisibility(R.id.widget_metrics, View.VISIBLE)
                views.setViewVisibility(R.id.widget_state, View.GONE)
                views.setTextViewText(R.id.widget_waiting_number, counts.waitingText())
                views.setTextViewText(R.id.widget_open_number, counts.openText())
                views.setTextViewText(
                    R.id.widget_waiting_label,
                    context.resources.getQuantityString(R.plurals.widget_waiting, counts.waiting),
                )
                views.setTextViewText(R.id.widget_open_label, context.resources.getQuantityString(R.plurals.widget_open_tasks, counts.open))
                textColor(R.id.widget_waiting_number, if (calls) R.color.widget_waiting else secondary)
                textColor(R.id.widget_open_number, primary)
                textColor(R.id.widget_waiting_label, if (calls) R.color.widget_on_badge else secondary)
                textColor(R.id.widget_open_label, secondary)
                val box = if (calls) R.drawable.widget_badge else R.drawable.widget_cell
                views.setInt(R.id.widget_waiting_box, "setBackgroundResource", box)
                if (!small) {
                    views.setViewVisibility(R.id.widget_updated, View.VISIBLE)
                    val words = WidgetWords(yesterday = context.getString(R.string.widget_yesterday))
                    views.setTextViewText(
                        R.id.widget_updated,
                        WidgetCounts.updatedText(counts.updatedAt, now, words),
                    )
                    textColor(R.id.widget_updated, secondary)
                }
                val waiting = context.resources.getQuantityString(R.plurals.widget_a11y_waiting, counts.waiting, counts.waiting)
                val open = context.resources.getQuantityString(R.plurals.widget_a11y_open, counts.open, counts.open)
                views.setContentDescription(R.id.widget_root, context.getString(R.string.widget_a11y, waiting, open))
            }
        }
        views.setOnClickPendingIntent(R.id.widget_root, tapPendingIntent(context))
        return views
    }

    internal fun views(context: Context, snapshot: WidgetSnapshot?, state: WidgetState, now: Long): RemoteViews =
        RemoteViews(
            mapOf(
                BASE to bind(context, R.layout.widget_small, snapshot, state, now),
                WIDE to bind(context, R.layout.widget_wide, snapshot, state, now),
            ),
        )

    internal fun tapPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ShortcutRouterActivity::class.java).setAction(ShortcutRequest.TASKS.action)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    internal fun isSetUp(context: Context): Boolean =
        testSetUp ?: runCatching { SettingsStore(context).load()?.isValid() == true }.getOrDefault(false)
}
