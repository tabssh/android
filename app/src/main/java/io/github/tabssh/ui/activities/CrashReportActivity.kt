package io.github.tabssh.ui.activities

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.ui.dialogs.ReportIssueDialog
import io.github.tabssh.utils.logging.Logger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shown automatically after a crash in debug builds.
 * Displays the full stack trace with Copy / Paste-Issue / Restart options
 * so developers don't need ADB to diagnose crashes.
 */
class CrashReportActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_crash_report)

        // Prevent accidentally dismissing the crash screen
        onBackPressedDispatcher.addCallback(this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Do nothing — force the user to tap Restart, Copy, or Paste / Issue
                }
            }
        )

        // Prefer Intent extras (in-process, no disk race) then fall back to
        // SharedPreferences (survives process restart by the activity manager).
        val prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(this, TabSSHApplication.STARTUP_PREFS)
        val stackTrace =
            intent.getStringExtra(TabSSHApplication.EXTRA_CRASH_TRACE)
                ?: prefs.getString(TabSSHApplication.KEY_LAST_CRASH, null)
                ?: getString(R.string.crash_report_no_details)
        val crashTime =
            intent.getLongExtra(TabSSHApplication.EXTRA_CRASH_TIME, 0L)
                .takeIf { it > 0L }
                ?: prefs.getLong(TabSSHApplication.KEY_CRASH_TIME, 0L)
        val crashThread =
            intent.getStringExtra(TabSSHApplication.EXTRA_CRASH_THREAD)
                ?: prefs.getString(TabSSHApplication.KEY_CRASH_THREAD, getString(R.string.settings_value_unknown))
                ?: getString(R.string.settings_value_unknown)

        prefs.edit()
            .remove(TabSSHApplication.KEY_LAST_CRASH)
            .remove(TabSSHApplication.KEY_CRASH_TIME)
            .remove(TabSSHApplication.KEY_CRASH_THREAD)
            .apply()

        val timestamp = if (crashTime > 0) {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(crashTime))
        } else ""

        findViewById<TextView>(R.id.text_timestamp).text = timestamp
        findViewById<TextView>(R.id.text_thread).text = getString(R.string.crash_report_thread_label, crashThread)
        findViewById<TextView>(R.id.text_stacktrace).text = stackTrace

        findViewById<MaterialButton>(R.id.btn_copy).setOnClickListener {
            // Route through ClipboardHelper so a crash-report copy cancels any pending sensitive clear.
            io.github.tabssh.utils.ClipboardHelper.copy(this, label = "Crash", text = stackTrace, sensitive = false)
            Toast.makeText(this, getString(R.string.dialog_copied_to_clipboard_toast), Toast.LENGTH_SHORT).show()
        }

        // "Paste / Issue" — upload the sanitized crash to a paste service and
        // optionally open a pre-filled GitHub issue, identical to the flow used
        // by the Debug / App Log viewers in MainActivity.
        // The raw stackTrace shown on-screen is kept as-is for developer
        // readability; we sanitize (strip IPs, hostnames, credentials, keys)
        // only for the version that leaves the device.
        findViewById<MaterialButton>(R.id.btn_paste_issue).setOnClickListener {
            val sanitized = Logger.sanitize(stackTrace)
            ReportIssueDialog
                .create(sanitized, "crash")
                .show(supportFragmentManager, "report_issue")
        }

        findViewById<MaterialButton>(R.id.btn_restart).setOnClickListener {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
            )
        }
    }
}
