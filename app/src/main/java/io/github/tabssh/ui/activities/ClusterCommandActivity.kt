package io.github.tabssh.ui.activities
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.github.tabssh.R
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.cluster.ClusterCommandExecutor
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.showErrorSnackbar
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ClusterCommandActivity : TabSSHActivity() {

    private lateinit var app: TabSSHApplication
    private lateinit var executor: ClusterCommandExecutor

    private lateinit var connectionList: RecyclerView
    private lateinit var commandInput: EditText
    private lateinit var executeButton: Button
    private lateinit var cancelButton: Button
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var progressText: TextView
    private lateinit var resultsView: RecyclerView
    private lateinit var emptyStateLayout: View
    private lateinit var contentLayout: View
    private lateinit var addConnectionButton: Button
    private lateinit var searchConnections: EditText
    private lateinit var selectAllButton: Button
    private lateinit var selectNoneButton: Button
    private lateinit var selectedCountText: TextView
    private lateinit var commandHistoryChips: ChipGroup
    private lateinit var fromSnippetButton: Button
    private lateinit var prefs: SharedPreferences

    private val selectedConnections = mutableListOf<ConnectionProfile>()
    private val commandHistory = mutableListOf<String>()
    private val results = mutableListOf<ClusterCommandExecutor.ExecutionResult>()
    private var allConnections = listOf<ConnectionProfile>()
    private var allGroupNames = emptyMap<String, String>()
    private var connectionAdapter: ConnectionSelectionAdapter? = null

    // Which result cards the user collapsed: UI-local state, kept across rotation and process death (not in preferences)
    private var restoredCollapsed: IntArray? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        resultsAdapter?.let { outState.putIntArray(STATE_COLLAPSED, it.collapsed().toIntArray()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredCollapsed = savedInstanceState?.getIntArray(STATE_COLLAPSED)
        setContentView(R.layout.activity_cluster_command)

        app = tabSSHApp
        executor = ClusterCommandExecutor(app)
        prefs = io.github.tabssh.storage.preferences.NamedPreferences.open(this, "cluster_commands")

        setupToolbar()
        setupViews()
        loadConnections()
        loadCommandHistory()
        observeProgress()

        Logger.d("ClusterCommandActivity", "Activity created")
    }

    private fun setupToolbar() {
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.title = getString(R.string.nav_item_cluster_commands)
    }

    private fun setupViews() {
        connectionList = findViewById(R.id.connection_list)
        commandInput = findViewById(R.id.command_input)
        executeButton = findViewById(R.id.execute_button)
        cancelButton = findViewById(R.id.cancel_button)
        progressBar = findViewById(R.id.progress_bar)
        progressText = findViewById(R.id.progress_text)
        resultsView = findViewById(R.id.results_view)
        emptyStateLayout = findViewById(R.id.layout_empty_state)
        contentLayout = findViewById(R.id.cluster_content)
        addConnectionButton = findViewById(R.id.button_add_connection)
        searchConnections = findViewById(R.id.search_connections)
        selectAllButton = findViewById(R.id.button_select_all)
        selectNoneButton = findViewById(R.id.button_select_none)
        selectedCountText = findViewById(R.id.selected_count)
        commandHistoryChips = findViewById(R.id.command_history_chips)
        fromSnippetButton = findViewById(R.id.button_from_snippet)

        connectionList.layoutManager = LinearLayoutManager(this)
        resultsView.layoutManager = LinearLayoutManager(this)

        executeButton.setOnClickListener { executeCommand() }
        cancelButton.setOnClickListener { cancelExecution() }
        addConnectionButton.setOnClickListener {
            startActivity(Intent(this, ConnectionEditActivity::class.java))
        }

        // Search/filter connections
        searchConnections.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filterConnections(s?.toString() ?: "")
            }
        })

        // Select all button
        selectAllButton.setOnClickListener {
            connectionAdapter?.selectAll()
            updateSelectedCount()
        }

        // Select none button
        selectNoneButton.setOnClickListener {
            connectionAdapter?.selectNone()
            selectedConnections.clear()
            updateSelectedCount()
        }

        // From Snippet button
        fromSnippetButton.setOnClickListener {
            showSnippetPicker()
        }

        cancelButton.visibility = View.GONE
    }

    private fun loadCommandHistory() {
        commandHistory.clear()
        val json = prefs.getString("command_history_ordered", null)
        if (json != null) {
            try {
                val arr = org.json.JSONArray(json)
                for (i in 0 until arr.length()) commandHistory.add(arr.getString(i))
            } catch (_: org.json.JSONException) {
                // Corrupt entry — start over rather than crash.
            }
        } else {
            // One-time migration from the old StringSet storage, which lost
            // recency order. Order within the set is arbitrary but preserved
            // from here on; the old key is removed after migrating.
            val legacy = prefs.getStringSet("command_history", null)
            if (legacy != null) {
                commandHistory.addAll(legacy.take(10))
                prefs.edit()
                    .putString("command_history_ordered", org.json.JSONArray(commandHistory).toString())
                    .remove("command_history")
                    .apply()
            }
        }
        // Keep last 10 commands
        while (commandHistory.size > 10) {
            commandHistory.removeAt(commandHistory.lastIndex)
        }
        updateHistoryChips()
    }

    private fun saveCommandToHistory(command: String) {
        if (command.isBlank()) return

        // Add to beginning, remove duplicates
        commandHistory.remove(command)
        commandHistory.add(0, command)

        // Keep only last 10
        while (commandHistory.size > 10) {
            commandHistory.removeAt(commandHistory.lastIndex)
        }

        // Save as an ordered JSON array — a StringSet has no defined order and
        // scrambled the most-recent-first history across restarts.
        prefs.edit()
            .putString("command_history_ordered", org.json.JSONArray(commandHistory).toString())
            .apply()
        updateHistoryChips()
    }

    private fun updateHistoryChips() {
        commandHistoryChips.removeAllViews()

        // Show only 5 most recent
        for (command in commandHistory.take(5)) {
            val chip = Chip(this).apply {
                text = if (command.length > 20) command.take(20) + "..." else command
                isClickable = true
                isCheckable = false
                setOnClickListener {
                    commandInput.setText(command)
                }
            }
            commandHistoryChips.addView(chip)
        }
    }

    private fun showSnippetPicker() {
        lifecycleScope.launch {
            val snippets = withContext(Dispatchers.IO) {
                app.database.snippetDao().getAllSnippets().first()
            }

            if (snippets.isEmpty()) {
                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.cluster_toast_no_snippets), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                return@launch
            }

            val snippetNames = snippets.map { it.name }.toTypedArray()

            runOnUiThread {
                MaterialAlertDialogBuilder(this@ClusterCommandActivity)
                    .setTitle(getString(R.string.cluster_select_snippet_title))
                    .setItems(snippetNames) { _, which ->
                        val selectedSnippet = snippets[which]
                        commandInput.setText(selectedSnippet.command)
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }
        }
    }

    private fun filterConnections(query: String) {
        val filtered = if (query.isEmpty()) {
            allConnections
        } else {
            allConnections.filter { connection ->
                connection.name.contains(query, ignoreCase = true) ||
                    connection.host.contains(query, ignoreCase = true) ||
                    connection.username.contains(query, ignoreCase = true)
            }
        }
        connectionAdapter?.updateConnections(filtered, allGroupNames)
    }

    private fun updateSelectedCount() {
        val count = selectedConnections.size
        selectedCountText.text = getString(R.string.cluster_selected_count, count)
        updateExecuteButton()
    }

    private fun loadConnections() {
        lifecycleScope.launch {
            combine(
                app.database.connectionDao().getAllConnections(),
                app.database.connectionGroupDao().getAllGroups()
            ) { connections, groups -> Pair(connections, groups) }
                .flowOn(Dispatchers.IO)
                .collectLatest { (connections, groups) ->
                    allConnections = connections
                    allGroupNames = groups.associate { it.id to it.name }
                    if (connections.isEmpty()) {
                        emptyStateLayout.visibility = View.VISIBLE
                        contentLayout.visibility = View.GONE
                    } else {
                        emptyStateLayout.visibility = View.GONE
                        contentLayout.visibility = View.VISIBLE
                        connectionAdapter = ConnectionSelectionAdapter(
                            connections,
                            selectedConnections,
                            onSelectionChanged = { profile, isSelected ->
                                if (isSelected) {
                                    if (!selectedConnections.contains(profile)) {
                                        selectedConnections.add(profile)
                                    }
                                } else {
                                    selectedConnections.remove(profile)
                                }
                                updateSelectedCount()
                            },
                            groupNames = allGroupNames
                        )
                        connectionList.adapter = connectionAdapter
                        updateSelectedCount()
                    }
                }
        }
    }

    private fun observeProgress() {
        // Running hosts show what they have printed so far; finished hosts show their result.
        lifecycleScope.launch {
            kotlinx.coroutines.flow.combine(executor.progress, executor.live) { progress, live -> progress to live }
                .collectLatest { (progress, live) ->
                    if (progress.total == 0) return@collectLatest
                    val done = progress.results.map { it.profile.id }.toSet()
                    val running = selectedConnections.filter { it.id !in done }.map { profile ->
                        ClusterCommandExecutor.ExecutionResult(
                            profile = profile,
                            success = false,
                            output = live[profile.id].orEmpty(),
                            executionTimeMs = 0,
                            running = true
                        )
                    }
                    showResults(progress.results + running)
                }
        }
        lifecycleScope.launch {
            executor.progress.collectLatest { progress ->
                runOnUiThread {
                    progressBar.max = progress.total
                    progressBar.progress = progress.completed

                    progressText.text = getString(
                        R.string.cluster_progress,
                        progress.completed,
                        progress.total,
                        progress.succeeded,
                        progress.failed
                    )

                    if (progress.completed == progress.total && progress.total > 0) {
                        executeButton.visibility = View.VISIBLE
                        cancelButton.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun executeCommand() {
        val command = commandInput.text.toString().trim()

        if (command.isEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.cluster_toast_enter_command), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }

        if (selectedConnections.isEmpty()) {
            com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.connections_selection_none), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }

        executeButton.visibility = View.GONE
        cancelButton.visibility = View.VISIBLE
        results.clear()

        // Save command to history
        saveCommandToHistory(command)

        lifecycleScope.launch {
            try {
                val timeoutMs = app.preferencesManager.getClusterTimeoutMs()
                val maxConcurrent = app.preferencesManager.getClusterMaxConcurrent()

                val executionResults = executor.executeOnCluster(
                    selectedConnections,
                    command,
                    timeoutMs,
                    maxConcurrent
                )

                results.addAll(executionResults)

                com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.cluster_toast_execution_complete), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Logger.e("ClusterCommandActivity", "Execution failed", e)
                showErrorSnackbar(retry = { executeCommand() })
            }
        }
    }

    private fun cancelExecution() {
        executor.cancelAll()
        executeButton.visibility = View.VISIBLE
        cancelButton.visibility = View.GONE
        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.cluster_toast_execution_cancelled), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
    }

    private var resultsAdapter: ClusterResultsAdapter? = null

    /** The whole output of one host in a scrollable, selectable dialog that uses the full screen height. */
    private fun showFullOutput(title: String, output: String) {
        val text = TextView(this).apply {
            this.text = output
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            val pad = resources.getDimensionPixelSize(R.dimen.space_md)
            setPadding(pad, pad, pad, pad)
        }
        val scroll = androidx.core.widget.NestedScrollView(this).apply { addView(text) }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private companion object {
        const val STATE_COLLAPSED = "cluster_collapsed_results"
    }

    private fun showResults(results: List<ClusterCommandExecutor.ExecutionResult>) {
        val current = resultsAdapter
        if (current != null && resultsView.adapter === current) {
            current.submit(results)
            return
        }
        val adapter = ClusterResultsAdapter(results, { output -> copyToClipboard(output) }) { title, output ->
            showFullOutput(title, output)
        }
        restoredCollapsed?.let { adapter.restoreCollapsed(it) }
        restoredCollapsed = null
        resultsAdapter = adapter
        resultsView.adapter = adapter
    }

    private fun copyToClipboard(text: String) {
        io.github.tabssh.utils.ClipboardHelper.copy(this, getString(R.string.cluster_clipboard_label), text, sensitive = false)
        com.google.android.material.snackbar.Snackbar.make(findViewById(android.R.id.content), getString(R.string.cluster_toast_output_copied), com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
    }

    private fun updateExecuteButton() {
        executeButton.isEnabled = selectedConnections.isNotEmpty()
    }

    // Adapter classes

    private class ConnectionSelectionAdapter(
        private var connections: List<ConnectionProfile>,
        private val selectedSet: MutableList<ConnectionProfile>,
        private val onSelectionChanged: (ConnectionProfile, Boolean) -> Unit,
        private var groupNames: Map<String, String> = emptyMap()
    ) : RecyclerView.Adapter<ConnectionSelectionAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val checkbox: CheckBox = view.findViewById(R.id.connection_checkbox)
            val name: TextView = view.findViewById(R.id.connection_name)
            val host: TextView = view.findViewById(R.id.connection_host)
            val groupBadge: TextView = view.findViewById(R.id.connection_group_badge)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_cluster_connection, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val connection = connections[position]
            holder.name.text = connection.name
            holder.host.text = "${connection.username}@${connection.host}:${connection.port}"

            // Group badge
            val groupName = connection.groupId?.let { groupNames[it] }
            if (groupName != null) {
                holder.groupBadge.visibility = android.view.View.VISIBLE
                holder.groupBadge.text = holder.groupBadge.context.getString(R.string.cluster_group_badge, groupName)
            } else {
                holder.groupBadge.visibility = android.view.View.GONE
            }

            // Remove listener to prevent triggering during setChecked
            holder.checkbox.setOnCheckedChangeListener(null)
            holder.checkbox.isChecked = selectedSet.contains(connection)
            holder.checkbox.setOnCheckedChangeListener { _, isChecked ->
                onSelectionChanged(connection, isChecked)
            }

            // Allow clicking anywhere on the item to toggle
            holder.itemView.setOnClickListener {
                holder.checkbox.isChecked = !holder.checkbox.isChecked
            }
        }

        override fun getItemCount() = connections.size

        fun updateConnections(newConnections: List<ConnectionProfile>, newGroupNames: Map<String, String> = groupNames) {
            val old = connections
            val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(
                object : androidx.recyclerview.widget.DiffUtil.Callback() {
                    override fun getOldListSize(): Int = old.size
                    override fun getNewListSize(): Int = newConnections.size
                    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean = old[oldItemPosition].id == newConnections[newItemPosition].id
                    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean = old[oldItemPosition] == newConnections[newItemPosition] &&
                        groupNames == newGroupNames
                }
            )
            connections = newConnections
            groupNames = newGroupNames
            diff.dispatchUpdatesTo(this)
        }

        fun selectAll() {
            // Skip-DiffUtil rationale: list content unchanged — only the
            // external `selectedSet` membership that each row reads at bind
            // time. Range-change forces a rebind without invalidating
            // off-screen view holders.
            selectedSet.clear()
            selectedSet.addAll(connections)
            notifyItemRangeChanged(0, itemCount)
        }

        fun selectNone() {
            // Skip-DiffUtil rationale: same as selectAll — selection state
            // lives outside the data list.
            selectedSet.clear()
            notifyItemRangeChanged(0, itemCount)
        }
    }

    private class ClusterResultsAdapter(
        private var results: List<ClusterCommandExecutor.ExecutionResult>,
        private val onCopyOutput: (String) -> Unit,
        private val onOpenOutput: (String, String) -> Unit
    ) : RecyclerView.Adapter<ClusterResultsAdapter.ViewHolder>() {

        fun collapsed(): Set<Int> = collapsedItems

        fun restoreCollapsed(positions: IntArray) {
            collapsedItems.clear()
            collapsedItems.addAll(positions.toList())
        }

        /** Replace the rows as hosts finish or print more; collapsed rows stay collapsed. */
        fun submit(next: List<ClusterCommandExecutor.ExecutionResult>) {
            results = next
            notifyDataSetChanged()
        }

        // Output starts expanded so every host's full output is visible; tracks the ones the user collapsed
        private val collapsedItems = mutableSetOf<Int>()

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.result_name)
            val status: TextView = view.findViewById(R.id.result_status)
            val output: TextView = view.findViewById(R.id.result_output)
            val outputRegion: View = view.findViewById(R.id.result_output_region)
            val openButton: ImageButton = view.findViewById(R.id.button_open_output)
            val time: TextView = view.findViewById(R.id.result_time)
            val copyButton: ImageButton = view.findViewById(R.id.button_copy_output)
            val toggleButton: ImageButton = view.findViewById(R.id.button_toggle_output)
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(R.layout.item_cluster_result, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val result = results[position]
            val outputText = listOfNotNull(result.output.ifEmpty { null }, result.error?.ifEmpty { null })
                .joinToString("\n")
                .ifEmpty { holder.itemView.context.getString(R.string.cluster_no_output) }

            holder.name.text = result.profile.name
            holder.status.text = holder.itemView.context.getString(
                when {
                    result.running -> R.string.cluster_status_running
                    result.success -> R.string.cluster_status_success
                    else -> R.string.cluster_status_failed
                }
            )
            holder.output.text = outputText
            holder.time.text = if (result.running) "" else io.github.tabssh.utils.Format.duration(holder.itemView.context, result.executionTimeMs)

            holder.status.setTextColor(
                if (result.success || result.running) androidx.core.content.ContextCompat.getColor(holder.status.context, R.color.status_success) else androidx.core.content.ContextCompat.getColor(holder.status.context, R.color.status_error)
            )

            // Handle expanded state
            val isExpanded = !collapsedItems.contains(position)
            holder.outputRegion.visibility = if (isExpanded) View.VISIBLE else View.GONE
            holder.toggleButton.setImageResource(
                if (isExpanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more
            )

            // Toggle button click
            holder.toggleButton.setOnClickListener {
                if (!collapsedItems.remove(position)) collapsedItems.add(position)
                notifyItemChanged(position)
            }

            holder.openButton.setOnClickListener { onOpenOutput(result.profile.name, outputText) }

            // Copy button click
            holder.copyButton.setOnClickListener {
                onCopyOutput(outputText)
            }

            // Click on card header to toggle
            holder.itemView.setOnClickListener {
                if (!collapsedItems.remove(position)) collapsedItems.add(position)
                notifyItemChanged(position)
            }
        }

        override fun getItemCount() = results.size
    }
}
