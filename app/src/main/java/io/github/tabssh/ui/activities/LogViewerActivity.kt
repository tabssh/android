package io.github.tabssh.ui.activities

import androidx.activity.viewModels
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.tabssh.R
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.replaceAllWithDiff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Activity to view application logs
 */
class LogViewerActivity : TabSSHActivity() {
    
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var adapter: LogEntryAdapter
    private val logEntries = mutableListOf<LogEntry>()

    // Full unfiltered set from the last loadLogs() — file-based lines plus the
    // in-memory ring. Filtering runs against this so file entries are kept.
    private val allLogEntries = mutableListOf<LogEntry>()
    
    data class LogEntry(
        val timestamp: String,
        val level: String,
        val tag: String,
        val message: String
    )
    
    private val filterModel: io.github.tabssh.ui.filters.ListFilterViewModel by viewModels()
    private lateinit var filterSurface: io.github.tabssh.ui.filters.FilterSurface

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log_viewer)
        
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.setTitle(R.string.log_viewer_title_application_logs)
        
        // Initialize views
        recyclerView = findViewById(R.id.recycler_logs)
        emptyView = findViewById(R.id.text_empty_logs)
        
        filterSurface = io.github.tabssh.ui.filters.FilterSurface(this, filterModel, listOf(R.string.log_viewer_filter_all, R.string.log_viewer_filter_errors_only, R.string.log_viewer_filter_warnings, R.string.log_viewer_filter_info, R.string.log_viewer_filter_debug), emptyList()) { applyFilter(filterModel.filter) }
        filterSurface.attach(findViewById(R.id.filter_row_include), findViewById(R.id.filter_chips), findViewById(R.id.filter_sort_button))

        // Setup RecyclerView
        adapter = LogEntryAdapter(logEntries)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter
        
        // Load logs
        loadLogs()
    }
    
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.log_viewer_menu, menu)
        filterSurface.prepareMenu(menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        filterSurface.prepareMenu(menu)
        return super.onPrepareOptionsMenu(menu)
    }
    
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_copy -> {
                copyLogsToClipboard()
                true
            }
            R.id.action_filters -> filterSurface.handle(item)
            R.id.action_export -> {
                exportLogs()
                true
            }
            R.id.action_refresh -> {
                loadLogs()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /**
     * Copy all logs to clipboard
     */
    private fun copyLogsToClipboard() {
        if (logEntries.isEmpty()) {
            android.widget.Toast.makeText(
                this,
                getString(R.string.log_viewer_no_logs_to_copy),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }

        val logsText = buildString {
            append("TabSSH Application Logs\n")
            append("Copied: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}\n")
            append("=".repeat(60) + "\n\n")

            logEntries.forEach { log ->
                append("${log.timestamp} [${log.level}] ${log.tag}: ${log.message}\n")
            }
        }

        io.github.tabssh.utils.ClipboardHelper.copy(this, "TabSSH Logs", logsText, sensitive = false)

        android.widget.Toast.makeText(
            this,
            getString(R.string.log_viewer_copied_to_clipboard, logEntries.size),
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
    
    /**
     * Load logs from internal storage
     */
    private fun loadLogs() {
        lifecycleScope.launch {
            try {
                // Disk reads must be off Main — readLines() on a multi-MB
                // log file on slow flash would block the UI thread.
                val collected = withContext(Dispatchers.IO) {
                    val acc = mutableListOf<LogEntry>()
                    // The app log (tabssh_app.log), which Logger writes
                    // unconditionally in every build variant. The previous
                    // hardcoded "tabssh.log" was never written by anything, so
                    // this branch always contributed zero entries and the
                    // screen silently fell back to the debug log — which
                    // does not exist at all unless debug logging is on.
                    val logFile = Logger.getAppLogFile()
                    if (logFile != null && logFile.exists()) {
                        logFile.useLines { seq ->
                            seq.forEach { line ->
                                parseLogLine(line)?.let { acc.add(it) }
                            }
                        }
                    }
                    Logger.getRecentLogs().forEach { acc.add(it) }
                    acc
                }

                allLogEntries.clear()
                allLogEntries.addAll(collected)

                adapter.replaceAllWithDiff(
                    items = logEntries,
                    newItems = collected,
                    areItemsTheSame = { a, b ->
                        // No DB id — compose a stable identity from the parsed
                        // fields. Two log lines with identical timestamp+tag+
                        // message are effectively the same row.
                        a.timestamp == b.timestamp && a.tag == b.tag && a.message == b.message
                    }
                )

                resetEmptyView()
                if (logEntries.isEmpty()) {
                    recyclerView.visibility = View.GONE
                    emptyView.visibility = View.VISIBLE
                } else {
                    recyclerView.visibility = View.VISIBLE
                    emptyView.visibility = View.GONE
                }
                // A filter chosen before a reload or a rotation still applies to the fresh set
                if (filterModel.filter != 0) applyFilter(filterModel.filter)

            } catch (e: Exception) {
                Logger.e("LogViewer", "Failed to load logs", e)
                android.widget.Toast.makeText(
                    this@LogViewerActivity,
                    getString(R.string.log_viewer_load_failed, e.message),
                    android.widget.Toast.LENGTH_LONG
                ).show()

                // A failed load must not look like an empty log file — distinct
                // error copy/color plus a tap-to-retry affordance.
                recyclerView.visibility = View.GONE
                emptyView.visibility = View.VISIBLE
                emptyView.text = getString(R.string.log_viewer_load_error_fmt, e.message ?: "")
                emptyView.setTextColor(
                    androidx.core.content.ContextCompat.getColor(this@LogViewerActivity, R.color.error)
                )
                emptyView.setOnClickListener { loadLogs() }
            }
        }
    }
    
    /**
     * Restores the empty-state view to its neutral "no logs" appearance,
     * undoing any load-error styling from a previous failed attempt.
     */
    private fun resetEmptyView() {
        emptyView.text = getString(R.string.log_viewer_empty_message)
        emptyView.setTextColor(
            androidx.core.content.ContextCompat.getColor(this, R.color.on_surface_variant)
        )
        emptyView.setOnClickListener(null)
    }

    /**
     * Parse a log line into a LogEntry
     */
    private fun parseLogLine(line: String): LogEntry? {
        return try {
            // Expected format: 2025-12-19 12:34:56 [INFO] TAG: Message
            val parts = line.split(" ", limit = 4)
            if (parts.size >= 4) {
                val timestamp = "${parts[0]} ${parts[1]}"
                val level = parts[2].removeSurrounding("[", "]")
                val tagAndMessage = parts[3].split(": ", limit = 2)
                val tag = tagAndMessage.getOrNull(0) ?: "Unknown"
                val message = tagAndMessage.getOrNull(1) ?: parts[3]
                LogEntry(timestamp, level, tag, message)
            } else null
        } catch (e: Exception) {
            null
        }
    }
    
    
    /**
     * Apply filter to logs
     */
    private fun applyFilter(filterIndex: Int) {
        // Filter the combined set from the last load (file lines + memory ring),
        // not just Logger.getRecentLogs(), so file-based entries survive filtering.
        val all: List<LogEntry> = allLogEntries.toList()
        val (filtered, filterName) = when (filterIndex) {
            0 -> Pair(all, "All")
            1 -> Pair(all.filter { it.level == "ERROR" }, "ERROR")
            2 -> Pair(all.filter { it.level == "WARN" }, "WARN")
            3 -> Pair(all.filter { it.level == "INFO" }, "INFO")
            4 -> Pair(all.filter { it.level == "DEBUG" }, "DEBUG")
            else -> Pair(all, "All")
        }

        adapter.replaceAllWithDiff(
            items = logEntries,
            newItems = filtered,
            areItemsTheSame = { a, b ->
                a.timestamp == b.timestamp && a.tag == b.tag && a.message == b.message
            }
        )

        // Update title to show current filter
        supportActionBar?.title = if (filterIndex == 0) {
            getString(R.string.log_viewer_title_application_logs)
        } else {
            getString(R.string.log_viewer_title_application_logs_filtered, filterName)
        }

        if (logEntries.isEmpty()) {
            recyclerView.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
        } else {
            recyclerView.visibility = View.VISIBLE
            emptyView.visibility = View.GONE
        }
    }
    
    /**
     * Export logs to file
     */
    private fun exportLogs() {
        lifecycleScope.launch {
            try {
                val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                val filename = "tabssh_logs_$timestamp.txt"
                
                val payload = buildString {
                    append("TabSSH Application Logs\n")
                    append("Exported: $timestamp\n")
                    append("=".repeat(80) + "\n\n")

                    logEntries.forEach { log ->
                        append("${log.timestamp} [${log.level}] ${log.tag}: ${log.message}\n")
                    }
                }
                // File I/O off the main thread — writing a multi-MB log to
                // external storage on the UI thread risked an ANR.
                withContext(Dispatchers.IO) {
                    File(getExternalFilesDir(null), filename).writeText(payload)
                }
                
                android.widget.Toast.makeText(
                    this@LogViewerActivity,
                    getString(R.string.log_viewer_exported, logEntries.size, filename),
                    android.widget.Toast.LENGTH_LONG
                ).show()

            } catch (e: Exception) {
                Logger.e("LogViewer", "Failed to export logs", e)
                android.widget.Toast.makeText(
                    this@LogViewerActivity,
                    getString(R.string.log_viewer_export_failed, e.message),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    
    /**
     * Adapter for log entries
     */
    inner class LogEntryAdapter(private val logs: List<LogEntry>) : 
        RecyclerView.Adapter<LogEntryAdapter.ViewHolder>() {
        
        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textTimestamp: TextView = view.findViewById(R.id.text_log_timestamp)
            val textLevel: TextView = view.findViewById(R.id.text_log_level)
            val textTag: TextView = view.findViewById(R.id.text_log_tag)
            val textMessage: TextView = view.findViewById(R.id.text_log_message)
        }
        
        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_log_entry, parent, false)
            return ViewHolder(view)
        }
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val log = logs[position]
            
            holder.textTimestamp.text = log.timestamp
            holder.textLevel.text = log.level
            holder.textTag.text = log.tag
            holder.textMessage.text = log.message
            
            // Color code by level
            val color = when (log.level) {
                "ERROR" -> androidx.core.content.ContextCompat.getColor(holder.textLevel.context, R.color.status_error)
                "WARN" -> androidx.core.content.ContextCompat.getColor(holder.textLevel.context, R.color.status_warning)
                "INFO" -> androidx.core.content.ContextCompat.getColor(holder.textLevel.context, R.color.status_success)
                "DEBUG" -> androidx.core.content.ContextCompat.getColor(holder.textLevel.context, R.color.status_info)
                else -> androidx.core.content.ContextCompat.getColor(holder.textLevel.context, R.color.status_neutral)
            }
            holder.textLevel.setTextColor(color)
        }
        
        override fun getItemCount() = logs.size
    }
}
