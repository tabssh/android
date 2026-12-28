package io.github.tabssh.ui.activities

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.R
import io.github.tabssh.services.SSHConnectionService

/** Confirms stopping the transient SSH foreground-service anchor. */
class ConfirmSshServiceStopActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ssh_service_stop_title)
            .setMessage(R.string.ssh_service_stop_message)
            .setPositiveButton(R.string.ssh_service_stop_confirm) { _, _ ->
                SSHConnectionService.stopService(this)
                finish()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
}
