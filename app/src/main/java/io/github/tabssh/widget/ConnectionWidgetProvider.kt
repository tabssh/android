package io.github.tabssh.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.ui.activities.MainActivity
import io.github.tabssh.ui.activities.TabTerminalActivity
import io.github.tabssh.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Widget provider for TabSSH connection widgets
 * Supports 4 sizes: 1x1, 2x1, 4x2, 4x4
 */
open class ConnectionWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        Logger.d("Widget", "onUpdate called for ${appWidgetIds.size} widgets")

        // AppWidgetProvider callbacks are broadcasts. A detached coroutine may
        // be killed as soon as onUpdate returns, leaving stale widget contents;
        // keep the broadcast alive until the Room reads and RemoteViews updates
        // have finished.
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                appWidgetIds.forEach { widgetId ->
                    loadAndUpdateWidget(context, appWidgetManager, widgetId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        Logger.d("Widget", "onDeleted called for ${appWidgetIds.size} widgets")
        
        val prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(context, PREFS_NAME)
        prefs.edit().apply {
            appWidgetIds.forEach { widgetId ->
                remove("connection_id_$widgetId")
            }
            apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "io.github.tabssh.widget"

        fun updateWidget(context: Context, appWidgetManager: AppWidgetManager, widgetId: Int) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                loadAndUpdateWidget(context, appWidgetManager, widgetId)
            }
        }

        private suspend fun loadAndUpdateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            widgetId: Int
        ) {
            val prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(context, PREFS_NAME)
            val connectionId = prefs.getString("connection_id_$widgetId", null)
            
            val widgetInfo = appWidgetManager.getAppWidgetInfo(widgetId) ?: return
            val layoutResId = when {
                widgetInfo.minWidth <= 40 -> R.layout.widget_1x1
                widgetInfo.minWidth <= 110 -> R.layout.widget_2x1
                widgetInfo.minWidth <= 250 -> R.layout.widget_4x2
                else -> R.layout.widget_4x4
            }
            
            if (connectionId != null) {
                // Was launching on Dispatchers.Main and calling a suspend
                // DAO func — Room dispatches its own IO so this never
                // actually blocked the main thread, but launching on IO
                // matches every other DAO call in the app and is harder
                // to misread later.
                try {
                    val app = context.applicationContext as TabSSHApplication
                    val connection = app.database.connectionDao().getConnectionById(connectionId)

                    if (connection != null) {
                        updateWidgetWithConnection(context, appWidgetManager, widgetId, connection, layoutResId)
                    } else {
                        updateWidgetEmpty(context, appWidgetManager, widgetId, layoutResId)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.e("Widget", "Failed to load connection", e)
                    updateWidgetEmpty(context, appWidgetManager, widgetId, layoutResId)
                }
            } else {
                updateWidgetEmpty(context, appWidgetManager, widgetId, layoutResId)
            }
        }

        private fun updateWidgetWithConnection(
            context: Context,
            appWidgetManager: AppWidgetManager,
            widgetId: Int,
            connection: ConnectionProfile,
            layoutResId: Int
        ) {
            val views = RemoteViews(context.packageName, layoutResId)
            
            when (layoutResId) {
                R.layout.widget_1x1 -> {
                    val icon = if (connection.keyId != null) "🔑" else "🖥️"
                    views.setTextViewText(R.id.widget_icon, icon)
                    views.setOnClickPendingIntent(R.id.widget_root, getConnectIntent(context, widgetId, connection))
                }
                R.layout.widget_2x1 -> {
                    val icon = if (connection.keyId != null) "🔑" else "🖥️"
                    views.setTextViewText(R.id.widget_icon, icon)
                    views.setTextViewText(R.id.widget_name, connection.name)
                    views.setTextViewText(R.id.widget_info, connectionInfoLabel(connection.username, connection.host))
                    views.setOnClickPendingIntent(R.id.widget_connect, getConnectIntent(context, widgetId, connection))
                }
                R.layout.widget_4x2, R.layout.widget_4x4 -> {
                    views.setTextViewText(R.id.widget_name, connection.name)
                    views.setTextViewText(R.id.widget_info, connectionInfoLabel(connection.username, connection.host))
                    // The layout's default label says "open app", but for a configured widget the tap connects.
                    views.setTextViewText(R.id.widget_open_app, context.getString(R.string.widget_tap_to_connect))
                    views.setOnClickPendingIntent(R.id.widget_open_app, getConnectIntent(context, widgetId, connection))
                }
            }
            
            appWidgetManager.updateAppWidget(widgetId, views)
        }

        private fun updateWidgetEmpty(
            context: Context,
            appWidgetManager: AppWidgetManager,
            widgetId: Int,
            layoutResId: Int
        ) {
            val views = RemoteViews(context.packageName, layoutResId)
            
            when (layoutResId) {
                R.layout.widget_1x1 -> {
                    views.setTextViewText(R.id.widget_icon, "📱")
                    views.setOnClickPendingIntent(R.id.widget_root, getMainIntent(context))
                }
                R.layout.widget_2x1 -> {
                    views.setTextViewText(R.id.widget_icon, "📱")
                    views.setTextViewText(R.id.widget_name, context.getString(R.string.app_name))
                    views.setTextViewText(R.id.widget_info, context.getString(R.string.widget_tap_to_configure))
                    views.setOnClickPendingIntent(R.id.widget_connect, getMainIntent(context))
                }
                R.layout.widget_4x2, R.layout.widget_4x4 -> {
                    // Reset the labels so a widget whose connection was deleted stops showing the stale name.
                    views.setTextViewText(R.id.widget_name, context.getString(R.string.app_name))
                    views.setTextViewText(R.id.widget_info, context.getString(R.string.widget_tap_to_configure))
                    views.setTextViewText(R.id.widget_open_app, context.getString(R.string.widget_tap_to_open_app))
                    views.setOnClickPendingIntent(R.id.widget_open_app, getMainIntent(context))
                }
            }
            
            appWidgetManager.updateAppWidget(widgetId, views)
        }

        private fun getConnectIntent(context: Context, widgetId: Int, connection: ConnectionProfile): PendingIntent {
            val intent = Intent(context, TabTerminalActivity::class.java).apply {
                putExtra("connection_id", connection.id)
                putExtra("auto_connect", true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            // ConnectionProfile.id is a UUID string, not an int — calling
            // .toInt() on it threw NumberFormatException on every widget tap.
            // Match QuickConnectWidgetProvider and use widgetId as the
            // PendingIntent request code, which is unique per placed widget
            // (Android's contract for AppWidgetManager).
            return PendingIntent.getActivity(
                context, widgetId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun getMainIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
            return PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun saveConnectionPref(context: Context, widgetId: Int, connectionId: String) {
            val prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(context, PREFS_NAME)
            prefs.edit().putString("connection_id_$widgetId", connectionId).apply()
        }

        // Each size variant registers as its own receiver, so widget ids must be queried per component —
        // the base component alone misses every widget placed as Widget2x1/Widget4x2/Widget4x4.
        internal val PROVIDER_CLASSES: List<Class<out ConnectionWidgetProvider>> = listOf(
            ConnectionWidgetProvider::class.java,
            Widget2x1::class.java,
            Widget4x2::class.java,
            Widget4x4::class.java
        )

        // The "user@host" line shown under the connection name; extracted so it is JVM-testable.
        internal fun connectionInfoLabel(username: String, host: String): String = "$username@$host"

        fun updateAllWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            PROVIDER_CLASSES.forEach { providerClass ->
                mgr.getAppWidgetIds(ComponentName(context, providerClass)).forEach { widgetId ->
                    updateWidget(context, mgr, widgetId)
                }
            }
        }
    }

    // Separate widget providers for different sizes (required by Android)
    class Widget2x1 : ConnectionWidgetProvider()
    class Widget4x2 : ConnectionWidgetProvider()
    class Widget4x4 : ConnectionWidgetProvider()
}
