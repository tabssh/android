package io.github.tabssh.ui.notifications

import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import io.github.tabssh.ssh.connection.ConnectionState
import io.github.tabssh.utils.NotificationHelper
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class SessionNotificationActionTest {
    @Test
    fun connectingGraphicalSessionCanBeCancelled() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val notification = NotificationHelper.buildGraphicalTabStatusNotification(
            context,
            tabId = "connecting-vnc",
            displayTitle = "host",
            protocolLabel = "VNC",
            state = ConnectionState.CONNECTING
        )

        assertTrue(notification.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
        val action = notification.actions.single()
        assertEquals(context.getString(R.string.cancel), action.title)
        assertNotNull(action.actionIntent)
    }

    @Test
    fun groupedSessionSummaryHasConfirmedDisconnectAllAction() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        NotificationHelper.postSshGroupSummary(context, 1)
        val posted = context.getSystemService(NotificationManager::class.java).activeNotifications
            .single { it.id == 1000 }

        val action = posted.notification.actions.single()
        assertEquals(context.getString(R.string.terminal_menu_disconnect_all), action.title)
        assertNotNull(action.actionIntent)
    }
}
