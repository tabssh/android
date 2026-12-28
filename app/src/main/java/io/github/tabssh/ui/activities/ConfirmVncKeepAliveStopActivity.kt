package io.github.tabssh.ui.activities

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.R
import io.github.tabssh.services.VncKeepAliveService

/** Confirms stopping the background keep-alive service from its notification action. */
class ConfirmVncKeepAliveStopActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.vnc_keep_alive_stop_title)
            .setMessage(R.string.vnc_keep_alive_stop_message)
            .setPositiveButton(R.string.vnc_keep_alive_stop_confirm) { _, _ ->
                VncKeepAliveService.stopService(this)
                finish()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
}
