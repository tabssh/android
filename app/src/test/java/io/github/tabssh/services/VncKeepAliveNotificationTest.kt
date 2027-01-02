package io.github.tabssh.services

import android.app.Application
import android.app.Notification
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class VncKeepAliveNotificationTest {
    @Test
    fun idleSessionSweepDoesNotExceedTheForegroundServiceGracePeriod() {
        assertTrue(VncKeepAliveService.IDLE_SWEEP_INTERVAL_MS <= 30_000L)
    }

    @Test
    fun ongoingNotificationHasConfirmedStopAction() {
        val service = Robolectric.buildService(VncKeepAliveService::class.java).create().get()
        val builder = VncKeepAliveService::class.java.getDeclaredMethod("buildNotification").apply {
            isAccessible = true
        }
        val notification = builder.invoke(service) as Notification

        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(
            notification.actions.any { action ->
                action.title == ApplicationProvider.getApplicationContext<android.content.Context>()
                    .getString(R.string.vnc_keep_alive_stop_action) && action.actionIntent != null
            }
        )
    }
}
