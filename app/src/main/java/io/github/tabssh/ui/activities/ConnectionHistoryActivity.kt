package io.github.tabssh.ui.activities

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import io.github.tabssh.R
import io.github.tabssh.utils.ThrowableMapper
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wave 3.5 — Read-only history view.
 *
 * Shows every connection that's ever been opened (`lastConnected > 0`)
 * sorted most-recent-first. Each row: name, target, time, count. Tap a row
 * to launch `TabTerminalActivity` for that connection.
 *
 * Built from the existing `connections` table — no separate history table,
 * no audit-log dependency, so we don't pay for storage we don't need.
 */
class ConnectionHistoryActivity : TabSSHActivity() {

    private val rowFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = tabSSHApp

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
        }
        // Shared app bar, inflated rather than hand-built so this programmatic
        // screen gets the same toolbar styling as every XML-defined screen.
        val appBar = layoutInflater.inflate(R.layout.include_app_bar, root, false)
        val toolbar = appBar.findViewById<Toolbar>(R.id.toolbar)
        toolbar.setTitle(R.string.nav_item_connection_history)
        root.addView(appBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        }
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8))
        }
        scroll.addView(listContainer)
        root.addView(scroll)

        setContentView(root)
        setSupportActionBar(toolbar)

        lifecycleScope.launch {
            try {
                val all = withContext(Dispatchers.IO) {
                    app.database.connectionDao().getRecentConnections(500)
                }.filter { it.lastConnected > 0 }
                runOnUiThread {
                    if (all.isEmpty()) {
                        val empty = TextView(this@ConnectionHistoryActivity).apply {
                            text = getString(R.string.conn_history_empty)
                            gravity = Gravity.CENTER
                            setPadding(dp(24))
                        }
                        listContainer.addView(empty)
                        return@runOnUiThread
                    }
                    for (c in all) {
                        listContainer.addView(buildRow(c))
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val mapped = ThrowableMapper.map(this@ConnectionHistoryActivity, "ConnectionHistory", e, "Failed to load history")
                showErrorSnackbar(message = getString(R.string.conn_history_load_failed, mapped.message))
            }
        }
    }

    private fun buildRow(c: io.github.tabssh.storage.database.entities.ConnectionProfile): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12))
            isClickable = true
            isFocusable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
        }
        if (c.colorTag != 0) {
            val strip = View(this).apply {
                val lp = LinearLayout.LayoutParams(dp(4), MATCH)
                lp.rightMargin = dp(8)
                layoutParams = lp
                setBackgroundColor(c.colorTag)
            }
            row.addView(strip)
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        }
        text.addView(
            TextView(this).apply {
                this.text = c.getDisplayName()
                textSize = 15f
            }
        )
        text.addView(
            TextView(this).apply {
                this.text = getString(
                    R.string.conn_history_row_subtitle,
                    c.username,
                    c.host,
                    c.port,
                    rowFormatter.format(Date(c.lastConnected)),
                    c.connectionCount
                )
                textSize = 12f
            }
        )
        row.addView(text)
        row.setOnClickListener {
            startActivity(
                Intent(this, TabTerminalActivity::class.java)
                    .putExtra("connection_id", c.id)
                    .putExtra("auto_connect", true)
            )
        }
        return row
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
