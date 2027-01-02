package io.github.tabssh.sftp

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import io.github.tabssh.utils.NotificationHelper
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TransferTaskRegistryTest {
    @Test
    fun notificationCancellationReachesActiveTransferAndCompletionRemovesIt() {
        val task = TransferTask(
            id = "notification-cancel-test",
            type = TransferType.DOWNLOAD,
            localPath = "local",
            remotePath = "remote/file",
            totalBytes = 10
        )

        assertTrue(TransferTaskRegistry.cancel(task.id))
        assertTrue(task.isCancelled())
        task.complete(TransferResult.Cancelled)
        assertFalse(TransferTaskRegistry.cancel(task.id))
    }

    @Test
    fun ongoingProgressNotificationOffersCancelAction() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val notification = NotificationHelper.showFileTransferProgress(
            context = context,
            notificationId = 82,
            fileName = "file.txt",
            bytesTransferred = 5,
            totalBytes = 10,
            transferId = "notification-cancel-test"
        )

        assertNotNull(notification)
        assertTrue(
            notification.actions.any { action ->
                action.title == context.getString(R.string.cancel) && action.actionIntent != null
            }
        )
    }
}
