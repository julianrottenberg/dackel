package nod.client.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * The system's entry to the widget. Only the system's own app widget broadcasts are read,
 * and from those only the widget ids. An outside intent can never change what it shows.
 */
class NodWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE -> {
                val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: return
                if (ids.isNotEmpty()) onUpdate(context, manager, ids)
            }
            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    onAppWidgetOptionsChanged(context, manager, id, Bundle())
                }
            }
            AppWidgetManager.ACTION_APPWIDGET_DELETED -> {
                val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: return
                onDeleted(context, ids)
            }
            AppWidgetManager.ACTION_APPWIDGET_ENABLED -> onEnabled(context)
            AppWidgetManager.ACTION_APPWIDGET_DISABLED -> onDisabled(context)
            Intent.ACTION_LOCALE_CHANGED -> {
                val component = ComponentName(context, NodWidgetProvider::class.java)
                NodWidget.refresh(context, manager, manager.getAppWidgetIds(component))
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        NodWidget.refresh(context, appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        NodWidget.refresh(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val component = ComponentName(context, NodWidgetProvider::class.java)
        val current = AppWidgetManager.getInstance(context)?.getAppWidgetIds(component) ?: IntArray(0)
        val remaining = current.filterNot { it in appWidgetIds.toSet() }
        if (remaining.isEmpty()) WidgetStore(context).clear()
    }

    override fun onDisabled(context: Context) {
        WidgetStore(context).clear()
    }
}
