package io.github.tabssh.sftp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.tabssh.utils.logging.Logger

/** Handles the Cancel action on an ongoing transfer notification. */
class CancelTransferReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val transferId = intent.getStringExtra(EXTRA_TRANSFER_ID)
        if (transferId.isNullOrBlank()) {
            Logger.w(TAG, "Cancel-transfer notification action did not contain a transfer id")
            return
        }
        if (!TransferTaskRegistry.cancel(transferId)) {
            Logger.d(TAG, "Transfer $transferId is no longer active")
        }
    }

    companion object {
        const val EXTRA_TRANSFER_ID = "io.github.tabssh.extra.TRANSFER_ID"
        private const val TAG = "CancelTransferReceiver"
    }
}
